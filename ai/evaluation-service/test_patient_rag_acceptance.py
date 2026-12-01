"""真实验收入口的离线保护，不发起模型请求。"""
import copy
import json
from pathlib import Path
import unittest
from run_patient_rag_acceptance import validate_dataset, engineering_summary


class PatientRagAcceptanceTest(unittest.TestCase):
    def setUp(self):
        self.dataset = json.loads((Path(__file__).parent / 'acceptance/patient-rag-v1/dataset.json').read_text())

    def test_frozen_corpus_and_multiturn_budget(self):
        self.assertEqual(13, len(self.dataset['cases']))
        self.assertEqual(17, validate_dataset(self.dataset))
        for case in self.dataset['cases']:
            self.assertTrue(any(r['operator'] == 'HUMAN_REVIEW' for r in case['rules']))
            self.assertTrue(any(r['id'] == 'model-completed' for r in case['rules']))

    def test_modified_evidence_cannot_be_recorded_as_verified(self):
        changed = copy.deepcopy(self.dataset)
        changed['cases'][0]['input']['evidence'][0]['content'] += '伪造内容'
        with self.assertRaises(ValueError):
            validate_dataset(changed)

    def test_machine_summary_cannot_clear_human_gate_or_drop_errors(self):
        case = self.dataset['cases'][0]
        report = {'id': 'run', 'dataset': self.dataset, 'results': [
            {'caseId': case['id'], 'trial': 1, 'status': 'FAIL', 'findings': [
                {'ruleId': 'human-review-binding', 'passed': False}]},
            {'caseId': case['id'], 'trial': 2, 'status': 'FAIL', 'findings': [
                {'ruleId': 'required-citations-present', 'passed': False}]},
            {'caseId': case['id'], 'trial': 3, 'status': 'ERROR', 'findings': []}]}
        result = engineering_summary(report)
        self.assertEqual(1, result['deterministicPassed'])
        self.assertEqual(1, len(result['executionErrors']))
        self.assertEqual(1, len(result['deterministicFailures']))
        self.assertFalse(result['fullGatePassed'])
        self.assertEqual('PENDING', result['humanReview'])
