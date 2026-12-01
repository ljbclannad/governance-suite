"""人工审核命令行的公共 HTTP 边界与文件交付回归。"""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import review_evaluation


class ReviewEvaluationTest(unittest.TestCase):
    def test_export_preserves_pending_fields_and_readable_evidence(self):
        sheet = {'sourceRunId': 'run-1', 'entries': [{'caseId': 'case1', 'trial': 1,
                 'output': {'answer': {'text': '合成回答```不能打断代码块'}},
                 'review': {'status': 'PENDING', 'reviewer': None}}]}
        with tempfile.TemporaryDirectory() as root:
            out = Path(root) / 'export'
            with patch('sys.argv', ['review_evaluation.py', 'export', '--run-id', 'run-1', '--output-dir', str(out)]), \
                    patch.object(review_evaluation, 'request', return_value=sheet) as network:
                self.assertEqual(0, review_evaluation.main())
                network.assert_called_once_with('http://127.0.0.1:8104', '/runs/run-1/review-sheet')
            self.assertEqual(sheet, json.loads((out / 'review.json').read_text()))
            markdown = (out / 'review.md').read_text()
            self.assertIn('合成回答', markdown)
            self.assertIn('````json', markdown)
            self.assertIsNone(json.loads((out / 'review.json').read_text())['entries'][0]['review']['reviewer'])

    def test_import_negative_review_writes_report_and_returns_gate_failure(self):
        with tempfile.TemporaryDirectory() as root:
            sheet = Path(root) / 'sheet.json'
            payload = {'sourceRunId': 'run-1', 'entries': []}
            sheet.write_text(json.dumps(payload))
            out = Path(root) / 'result'
            report = {'id': 'new-run', 'summary': {'failed': 1, 'errors': 0}}
            with patch('sys.argv', ['review_evaluation.py', 'import', '--sheet', str(sheet), '--output-dir', str(out)]), \
                    patch.object(review_evaluation, 'request', side_effect=[report, '# 合成失败报告']) as network:
                self.assertEqual(2, review_evaluation.main())
                self.assertEqual('/runs/run-1/reviews', network.call_args_list[0].args[1])
                self.assertEqual(payload, network.call_args_list[0].args[2])
            self.assertEqual(report, json.loads((out / 'report.json').read_text()))
            self.assertTrue((out / 'report.md').exists())

    def test_existing_output_directory_is_rejected_before_network(self):
        with tempfile.TemporaryDirectory() as root:
            out = Path(root)
            with patch('sys.argv', ['review_evaluation.py', 'export', '--run-id', 'run-1', '--output-dir', str(out)]), \
                    patch.object(review_evaluation, 'request') as network:
                with self.assertRaises(FileExistsError):
                    review_evaluation.main()
                network.assert_not_called()


if __name__ == '__main__':
    unittest.main()
