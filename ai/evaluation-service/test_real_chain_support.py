"""不连接远端，验证完整链路验收的隔离限制与固定断言。"""
import unittest
import json
from unittest.mock import Mock
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch
from urllib.request import Request, urlopen
from urllib.error import HTTPError
from real_chain_support import RecordingProxy, read_request_body
from run_patient_rag_chain import freeze_dataset, sse_reply, verify_sources, history_saved, load_history


class RealChainSupportTest(unittest.TestCase):
    def test_chunked_request_is_not_forwarded_as_empty_json(self):
        self.assertEqual(b'{"q":1}', read_request_body(BytesIO(b'4\r\n{"q"\r\n3\r\n:1}\r\n0\r\n\r\n'), {'Transfer-Encoding':'chunked'}))
        self.assertEqual(b'abc',read_request_body(BytesIO(b'abc'),{'Content-Length':'3'}))

    def test_writes_only_reach_dataset_created_in_current_run(self):
        proxy=RecordingProxy.__new__(RecordingProxy)
        proxy.kind='ragflow';proxy.owned=set()
        self.assertTrue(proxy.allowed('POST','/api/v1/datasets',{'name':'kb_new'}))
        self.assertFalse(proxy.allowed('POST','/api/v1/datasets/poc/chunks',{}))
        proxy.owned.add('newid')
        self.assertFalse(proxy.allowed('POST','/api/v1/datasets',{'name':'kb_again'}))
        self.assertTrue(proxy.allowed('POST','/api/v1/datasets/newid/documents',{}))
        self.assertTrue(proxy.allowed('POST','/api/v1/retrieval',{'dataset_ids':['newid']}))
        self.assertFalse(proxy.allowed('POST','/api/v1/retrieval',{'dataset_ids':[]}))
        self.assertFalse(proxy.allowed('POST','/api/v1/retrieval',{'dataset_ids':['newid','poc']}))
        self.assertFalse(proxy.allowed('DELETE','/api/v1/datasets',{'ids':['newid']}))
        self.assertFalse(proxy.allowed('PUT','/api/v1/datasets/newid',{}))

    def test_sse_keeps_evidence_and_requires_done(self):
        text='data: {"type":"STATUS","stage":"evidence","details":{"items":[{"citationId":"E1"}]}}\n\ndata: {"type":"CONTENT","content":"回答[E1]"}\n\ndata: {"type":"DONE"}\n'
        result=sse_reply(text)
        self.assertTrue(result['success'])
        self.assertEqual('回答[E1]',result['message'])
        self.assertEqual('E1',result['patientVisibleEvidence'][0]['citationId'])
        self.assertFalse(sse_reply('data: {"type":"CONTENT","content":"部分"}\n')['success'])
        self.assertFalse(sse_reply('data: {"type":"ERROR"}\ndata: {"type":"DONE"}\n')['success'])

    def test_dataset_requires_real_search_and_never_drops_human_gate(self):
        dataset=freeze_dataset()
        self.assertEqual(8,len(dataset['cases']))
        for case in dataset['cases']:
            ids={rule['id'] for rule in case['rules']}
            self.assertTrue({'real-search','real-ragflow','generation-path','no-direct-generation','history-saved','human-review-binding'}.issubset(ids))

    def test_sources_must_be_retrieved_this_turn_and_cited(self):
        chunk={'docId':'doc','chunkId':'chunk','indexRevision':1,'content':'原文'}
        resources={'documents':{'a':{'chunks':[chunk]}}}
        card={**chunk,'citationId':'E1'}
        hit={k:v for k,v in chunk.items() if k!='indexRevision'}
        hit['metadata']={'indexRevision':1}
        self.assertTrue(verify_sources([card],[hit],resources,'回答[E1]'))
        self.assertFalse(verify_sources([card],[],resources,'历史回答[E1]'))
        self.assertFalse(verify_sources([card],[{**chunk,'content':'篡改原文'}],resources,'回答[E1]'))
        self.assertFalse(verify_sources([card],[chunk],resources,'回答[E1][E2]'))
        self.assertFalse(verify_sources([{**card,'indexRevision':2}],[chunk],resources,'回答[E1]'))

    def test_history_retains_newlines_and_binds_conversation(self):
        row={'conversationId':'current','question':'提问','answer':'第一行\n第二行\t引号"及反斜杠\\'}
        sandbox=Mock()
        sandbox.execute.return_value.stdout=json.dumps(row,ensure_ascii=False).encode().hex()+'\n'
        history=load_history(sandbox)
        self.assertEqual([row],history)
        response={'success':True,'conversationId':'current','message':row['answer']}
        self.assertTrue(history_saved(history,'提问',response))
        self.assertFalse(history_saved(history,'提问',{**response,'conversationId':'other'}))

    def test_failed_upstream_is_recorded_without_sensitive_error_text(self):
        with TemporaryDirectory() as folder:
            proxy=RecordingProxy('http://127.0.0.1:1','test-secret',Path(folder),'model')
            try:
                original_open=urlopen
                with patch('real_chain_support.urlopen',side_effect=OSError('secret error payload')):
                    with self.assertRaises(HTTPError) as result:
                        original_open(Request(proxy.base_url+'/v1/chat/completions',data=b'{"messages":[]}'),timeout=3)
                self.assertEqual(502,result.exception.code)
                self.assertEqual('OSError',proxy.records[0]['error'])
                self.assertNotIn('secret',json.dumps(proxy.records))
                self.assertEqual({'messages':[]},proxy.records[0]['request'])
            finally:
                proxy.close()
