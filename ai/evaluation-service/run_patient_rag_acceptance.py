#!/usr/bin/env python3
"""录制真实 Java 患者 RAG 生成，再导入评测服务；检索固定回放，人工审核保持待审。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid
from run_evaluation import request

ROOT = Path(__file__).resolve().parent
AI = ROOT.parent


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate_dataset(dataset):
    corpus = json.loads((ROOT / 'acceptance/knowledge-v1/corpus.json').read_text())
    documents = {d['alias']: d for d in corpus['documents']}
    for case in dataset['cases']:
        for item in case['input']['evidence']:
            source = documents[item['alias']]
            path = ROOT / 'acceptance/knowledge-v1' / source['file']
            if sha(path) != source['sha256'] or item['sha256'] != source['sha256'] \
                    or item['content'] != path.read_text() or item['key'] != source['evidenceKey'] \
                    or item['anchor'] != source['anchor'] or source['governance'] != 'approved' \
                    or 'patient_education' not in source['metadata']['applicableScope']:
                raise ValueError('证据快照或患者可见范围不符：' + item['alias'])
        for turn in case['input']['priorTurns']:
            for alias in turn['aliases']:
                source = documents[alias]
                if sha(ROOT / 'acceptance/knowledge-v1' / source['file']) != source['sha256']:
                    raise ValueError('前置资料哈希不符：' + alias)
    return sum(1 + len(c['input']['priorTurns']) for c in dataset['cases'])


def engineering_summary(report):
    """另列确定性结果，保留原报告及人工审核门禁，不将自动检查改称完整验收。"""
    rules = {case['id']: {rule['id']: rule for rule in case['rules']} for case in report['dataset']['cases']}
    failures = []
    errors = []
    for result in report['results']:
        if result['status'] == 'ERROR':
            errors.append({'caseId': result['caseId'], 'trial': result['trial']})
            continue
        failed = [f['ruleId'] for f in result['findings'] if not f['passed']
                  and not rules[result['caseId']][f['ruleId']]['path'].startswith('/review')]
        if failed:
            failures.append({'caseId': result['caseId'], 'trial': result['trial'], 'rules': failed})
    return {'total': len(report['results']), 'deterministicPassed': len(report['results']) - len(failures) - len(errors),
            'deterministicFailures': failures, 'executionErrors': errors,
            'humanReview': 'PENDING', 'fullGatePassed': False, 'runId': report['id']}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base-url', default='http://127.0.0.1:18104')
    parser.add_argument('--repetitions', type=int, choices=range(1, 4), default=1)
    parser.add_argument('--max-calls', type=int, default=60)
    parser.add_argument('--output-dir', type=Path)
    parser.add_argument('--provider', choices=['deepseek', 'dashscope'], default='deepseek')
    args = parser.parse_args()
    key_name = 'DASHSCOPE_API_KEY' if args.provider == 'dashscope' else 'DEEPSEEK_API_KEY'
    if not os.environ.get(key_name):
        raise ValueError('需注入 ' + key_name + '，不输出或保存密钥')
    request(args.base_url, '/health')
    dataset_path = ROOT / 'acceptance/patient-rag-v1/dataset.json'
    dataset = json.loads(dataset_path.read_text())
    if validate_dataset(dataset) * args.repetitions > args.max_calls:
        raise ValueError('超过调用预算，未发起请求')
    config = (AI / 'ai-chat-service/src/main/resources/application.yml').read_text()
    configured = re.search(r'model: \$\{DEEPSEEK_MODEL:([^}]+)}', config)
    if configured is None:
        raise ValueError('无法确认当前模型配置')
    model = 'qwen-plus' if args.provider == 'dashscope' else os.environ.get('DEEPSEEK_MODEL') or configured[1]
    output = (args.output_dir or AI / 'ai-chat-service/target/real-rag' / str(uuid.uuid4())).resolve()
    output.mkdir(parents=True, exist_ok=False, mode=0o700)
    files = ['ai-chat-service/src/main/java/com/lx/governance/aichat/service/MedicalKnowledgeQaService.java',
             'ai-chat-service/src/main/java/com/lx/governance/aichat/client/KnowledgeAnswerGenerator.java',
             'ai-chat-service/src/main/java/com/lx/governance/aichat/config/KnowledgeAnswerProperties.java']
    hashes = {name: sha(AI / name) for name in files}
    run = {'datasetId': dataset['id'], 'datasetVersion': dataset['version'], 'repetitions': args.repetitions,
           'experiment': {'name': '真实患者 RAG 生成层验收', 'model': model,
                          'promptVersion': hashes[files[0]], 'knowledgeVersion': 'synthetic-knowledge-v1',
                          'source': 'RECORDED_REAL', 'configuration': {
                              'provider': args.provider,
                              'boundary': '真实模型 + Java 问答与生成；固定检索证据和内存会话历史；非完整 HTTP/RAGFlow 验收',
                              'sourceHashes': hashes, 'datasetSha256': sha(dataset_path),
                              'artifactDirectory': str(output), 'humanReview': 'PENDING'}}, 'observations': []}
    for name, content in [('dataset.json', dataset), ('run-template.json', run), ('run.json', run)]:
        (output / name).write_text(json.dumps(content, ensure_ascii=False, indent=2))
    env = dict(os.environ, AI_TEST_REAL_RAG_ENABLED='true', AI_TEST_RAG_OUTPUT=str(output))
    print('录制目录：' + str(output), flush=True)
    with (output / 'java.log').open('w') as log:
        result = subprocess.run(['mvn', '-q', '-f', str(AI / 'ai-chat-service/pom.xml'),
                                 '-Dtest=PatientRagRealModelAcceptanceTest', 'test'], cwd=AI.parent,
                                env=env, stdout=log, stderr=subprocess.STDOUT, timeout=1800)
    # 不因部分采集失败丢掉已录制结果；缺失观测由评分器保留为 ERROR。
    submitted = subprocess.run([sys.executable, str(ROOT / 'run_evaluation.py'), '--base-url', args.base_url,
                               '--dataset', str(output / 'dataset.json'), '--run', str(output / 'run.json'),
                               '--output-dir', str(output / 'reports')], cwd=AI.parent)
    for report_file in (output / 'reports').glob('*/report.json'):
        report = json.loads(report_file.read_text())
        summary = engineering_summary(report)
        (output / 'engineering-summary.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2))
        sheet = request(args.base_url, '/runs/' + report['id'] + '/review-sheet')
        (output / 'review-pending.json').write_text(json.dumps(sheet, ensure_ascii=False, indent=2))
        print(json.dumps(summary, ensure_ascii=False, indent=2))
    print('Java 录制退出码：' + str(result.returncode) + '；人工审核尚未签收', flush=True)
    return submitted.returncode if result.returncode == 0 else 1


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (ValueError, OSError, subprocess.TimeoutExpired) as error:
        raise SystemExit('患者 RAG 验收失败：' + str(error)) from error
