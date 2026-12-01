#!/usr/bin/env python3
"""导出待审核清单或导入人工结论；只访问评测服务，不调用知识库和模型。"""
import argparse
import json
from pathlib import Path
import re
from urllib.error import HTTPError
from urllib.parse import quote

from run_evaluation import request


def save_json(path, value):
    with path.open('x', encoding='utf-8') as stream:
        json.dump(value, stream, ensure_ascii=False, indent=2)
        stream.write('\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest='action', required=True)
    for name in ('export', 'import'):
        command = actions.add_parser(name)
        command.add_argument('--base-url', default='http://127.0.0.1:8104')
        command.add_argument('--output-dir', type=Path, required=True, help='新目录，拒绝覆盖已有审核材料')
        if name == 'export':
            command.add_argument('--run-id', required=True)
        else:
            command.add_argument('--sheet', type=Path, required=True)
    args = parser.parse_args()
    if args.action == 'import':
        sheet = json.loads(args.sheet.read_text(encoding='utf-8'))
        if not isinstance(sheet, dict) or not isinstance(sheet.get('sourceRunId'), str) or not sheet['sourceRunId'].strip():
            raise ValueError('审核清单缺少 sourceRunId')
    # 在可能创建远端报告之前检查本地输出位置；本命令永不覆盖原件。
    args.output_dir.mkdir(mode=0o700, parents=True, exist_ok=False)
    if args.action == 'export':
        sheet = request(args.base_url, '/runs/' + quote(args.run_id, safe='') + '/review-sheet')
        save_json(args.output_dir / 'review.json', sheet)
        content = json.dumps(sheet, ensure_ascii=False, indent=2)
        fence = '`' * max(3, 1 + max((len(s) for s in re.findall(r'`+', content)), default=0))
        markdown = ('# 待人工审核清单\n\n只编辑 review.json 中每个条目的 review 对象；本文件用于阅读。\n\n'
                    '先核对问题、原始回答、证据和规则，再填写审核人、时间、依据、证据引用及四项布尔结论。'
                    '不通过请填 false；未审核保留 PENDING，不能填成通过。\n\n'
                    + fence + 'json\n' + content + '\n' + fence + '\n')
        (args.output_dir / 'review.md').write_text(markdown, encoding='utf-8')
        print(json.dumps({'sourceRunId': sheet['sourceRunId'], 'entries': len(sheet['entries']),
                          'outputDirectory': str(args.output_dir.resolve())}, ensure_ascii=False))
        return 0
    report = request(args.base_url, '/runs/' + quote(sheet['sourceRunId'], safe='') + '/reviews', sheet)
    save_json(args.output_dir / 'report.json', report)
    # 保存 JSON 后再取可读报告；后一步失败时仍可据 report.json 中的 id 取回已创建报告。
    markdown = request(args.base_url, '/runs/' + quote(report['id'], safe='') + '/report')
    (args.output_dir / 'report.md').write_text(markdown, encoding='utf-8')
    print(json.dumps({'runId': report['id'], 'summary': report['summary'],
                      'outputDirectory': str(args.output_dir.resolve())}, ensure_ascii=False))
    return 0 if report['summary']['failed'] == 0 and report['summary']['errors'] == 0 else 2


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError) as error:
        # 不输出可能含回答或审核意见的服务端响应正文。
        detail = 'HTTP ' + str(error.code) if isinstance(error, HTTPError) else type(error).__name__
        raise SystemExit('人工审核操作失败：' + detail + '；请检查清单、评测服务与输出目录。') from error
