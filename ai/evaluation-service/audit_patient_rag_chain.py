#!/usr/bin/env python3
"""对已录制真实链路重新核验来源和 MySQL 原文；不重放模型、不改原始记录。"""
import argparse
import json
from pathlib import Path
import shutil
import sys

from real_chain_support import AI
from run_evaluation import request
from run_patient_rag_acceptance import engineering_summary
from run_patient_rag_chain import history_saved, load_history, sse_reply, verify_sources
sys.path.insert(0, str(AI / 'scripts'))
from mysql_sandbox import MySqlSandbox


def audit(source, output, evaluation_url):
    source=source.resolve()
    root=source.parent
    workspace=Path(json.loads((root/'sandbox.json').read_text())['workspace']).resolve()
    if not workspace.name.startswith('ai-java-acceptance-') or not (workspace/'mysql.sock').exists():
        raise ValueError('只核验尚在运行的本轮隔离 MySQL；先保留交互式验收进程')
    # 不创建/启动/关闭数据库，只复用本轮已知 socket 的只读查询方法。
    sandbox=MySqlSandbox.__new__(MySqlSandbox)
    sandbox.socket=workspace/'mysql.sock'
    sandbox.binaries={'mysql':shutil.which('mysql')}
    history=load_history(sandbox)
    run=json.loads((source/'run.json').read_text())
    resources=json.loads((root/'resources.json').read_text())
    run['experiment']['configuration']['audit']={
        'source':str(source),'reason':'通过 HEX 读取 MySQL 原始 JSON，校验会话归属及本轮片段引用；原始采集结果保留',
        'changes':['historySaved','sourceMappingVerified','SSE conversationId'],
    }
    for observation in run['observations']:
        result=observation['output']
        if observation['caseId']=='stream':
            result['response']=sse_reply((source/'stream-sse.txt').read_text())
        result['trace']['history']=history
        result['verification']['historySaved']=history_saved(history,observation['input']['query'],result['response'])
        hits=[hit for row in result['trace']['knowledge'] if isinstance(row.get('response'),dict)
              for hit in (row['response'].get('data') or {}).get('results',[])]
        result['verification']['sourceMappingVerified']=verify_sources(
            result['response'].get('patientVisibleEvidence') or [],hits,resources,result['answer']['text'])
    output.mkdir(parents=True,exist_ok=False)
    (output/'run.json').write_text(json.dumps(run,ensure_ascii=False,indent=2))
    report=request(evaluation_url,'/runs',run)
    (output/'report.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
    sheet=request(evaluation_url,'/runs/'+report['id']+'/review-sheet')
    (output/'review-pending.json').write_text(json.dumps(sheet,ensure_ascii=False,indent=2))
    summary=engineering_summary(report)
    (output/'engineering-summary.json').write_text(json.dumps(summary,ensure_ascii=False,indent=2))
    print(json.dumps(summary,ensure_ascii=False,indent=2))


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--evaluation-url',default='http://127.0.0.1:18104')
    args=parser.parse_args()
    audit(args.source,args.output,args.evaluation_url)
