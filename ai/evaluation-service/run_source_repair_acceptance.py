#!/usr/bin/env python3
"""通过隔离 Java 知识库验收来源元数据、完整切片和已校对资料检索；不改已有库。"""
import argparse
from contextlib import ExitStack
import hashlib
import json
from pathlib import Path
import secrets
import re
import sys
import time
from urllib.request import Request, urlopen
import uuid

from real_chain_support import AI, JavaProcess, ragflow_key
from run_patient_rag_chain import json_call, wait_until
sys.path.insert(0, str(AI / 'scripts'))
from mysql_sandbox import MySqlSandbox
from run_java_acceptance import test_environment


def save(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n')


def frozen_cases():
    source = json.loads((AI/'knowledge-base-service/acceptance/ragflow-generalization-v1/preregistration.json').read_text())
    expected = {'G02':['D2-18-01'],'G07':['D3-15-02'],'G11':['D4-02-03'],
                'G12':['D4-04-04'],'G13':['D4-10-06'],'G14':['D4-04-04'],
                'G15':['D4-04-05'],'G18':['D5-11-07'],'G20':['D5-18-08'],
                'X06':['D3-15-02','D5-11-07']}
    result = [dict(id=q['id'],query=q['question'],expected=expected[q['id']],kind='已知缺陷回归')
              for q in source['questions'] if q['id'] in expected]
    result += [
        {'id':'H01','query':'蔬菜交换表中深色嫩茎叶花菜的质量和胡萝卜素定义是什么，混合蔬菜怎样搭配？','expected':['D2-18-01'],'kind':'扩展行列核对'},
        {'id':'H02','query':'成年一般人群超重肥胖运动方案中，靶心率怎样计算，静态和动态抗阻时间及组数如何区分？','expected':['D4-10-06'],'kind':'扩展行列核对'},
        {'id':'H03','query':'肥胖干预评价设计中，整群随机对照试验和混合方法研究各有什么优势和局限？','expected':['D5-18-08'],'kind':'扩展行列核对'}]
    return result


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output-dir',type=Path,required=True)
    parser.add_argument('--ragflow-url',default='http://127.0.0.1:9390')
    args=parser.parse_args()
    if not args.ragflow_url.startswith('http://127.0.0.1:'): raise ValueError('仅接受本机转发入口')
    root=args.output_dir.resolve();root.mkdir(parents=True,exist_ok=False,mode=0o700)
    pack=AI/'knowledge-base-service/acceptance/ragflow-source-repair-v1'
    manifest=json.loads((pack/'manifest.json').read_text())
    cases=frozen_cases();save(root/'cases.json',cases)
    key=ragflow_key()
    with ExitStack() as stack:
        sandbox=stack.enter_context(MySqlSandbox(tcp=True));sandbox.initialize(AI/'init-databases.sql')
        save(root/'sandbox.json',{'workspace':str(sandbox.workspace)})
        env=test_environment(sandbox);token=secrets.token_urlsafe(32)
        storage=root/'originals';storage.mkdir()
        env.update(AI_TEST_REAL_CHAIN_ENABLED='true',RAGFLOW_BASE_URL=args.ragflow_url,RAGFLOW_API_KEY=key,KB_SERVICE_TOKEN=token,
                   RAGFLOW_EMBEDDING_MODEL='f45889b3c85b4ae6afbb1565fde730c9',RAGFLOW_RERANK_MODEL='3d94dcf267334215a6a2c802b4831a2c',
                   RAGFLOW_PARSER_CONFIG_JSON=json.dumps({'GeneralChunker:SixApplesFall':{'chunk_token_size':4096,'delimiters':['\n\n'],'overlapped_percent':0,'enable_children':False}}),
                   AI_TEST_KB_RECOVERY_STORAGE_PATH=str(storage),AI_TEST_KB_RECOVERY_READY_FILE=str(root/'kb-ready.json'))
        kb=JavaProcess('knowledge-base-service','com.lx.governance.knowledgebase.ragflow.KnowledgeBaseRealChainMain',env,root,'kb',root/'kb-ready.json');stack.callback(kb.close)
        url=kb.info['baseUrl']
        created=json_call(url+'/api/kb',{'requestKey':'source-repair-'+uuid.uuid4().hex,'name':'来源元数据与解析修复隔离验收','description':'工程校对候选，不是正式医学知识发布'},token)['data']
        kbid=created['kbId'];resources={'kbId':kbid,'documents':{},'scope':'本轮新建；不得作为全量语料验收'};save(root/'resources.json',resources)
        state=wait_until(lambda:(s if (s:=json_call(url+'/api/kb/'+kbid,token=token)['data']).get('syncStatus')=='READY' else None),'建库')
        resources['datasetId']=state['datasetId'];save(root/'resources.json',resources)
        for document in manifest['documents']:
            raw=(pack/document['file']).read_bytes()
            if hashlib.sha256(raw).hexdigest()!=document['sha256']: raise ValueError('校正版哈希不符')
            boundary='repair-'+uuid.uuid4().hex
            fields={'title':document['title'],'tags':'doc_type:指南,source_type:guideline,population:成人','businessDomain':'medical',
                    'source':'original-pdf-engineering-correction','trustLevel':'HIGH','applicableScope':'patient_education,doctor_assistant',
                    'sourceMetadata':json.dumps(document['sourceMetadata'],ensure_ascii=False)}
            parts=[f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k,v in fields.items()]
            parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="{document["id"]}.md"\r\nContent-Type: text/markdown\r\n\r\n'.encode()+raw+f'\r\n--{boundary}--\r\n'.encode())
            req=Request(url+f'/api/kb/{kbid}/documents',data=b''.join(parts),headers={'Content-Type':'multipart/form-data; boundary='+boundary,'X-KB-Service-Token':token})
            with urlopen(req,timeout=30) as res: uploaded=json.load(res)['data']
            resources['documents'][document['id']]={'docId':uploaded['docId'],'metadata':document['sourceMetadata']};save(root/'resources.json',resources)
        # 上传全部完成后轮询；每个文档在同步 worker 内均经过真实 PATCH meta_fields。
        for alias, item in resources['documents'].items():
            path=url+f'/api/kb/{kbid}/documents/'+item['docId']
            state=wait_until(lambda:(s if (s:=json_call(path,token=token)['data']).get('status')=='READY' else None),'解析 '+alias,timeout=300)
            chunks=json_call(path+'/chunks',token=token)['data']
            if len(chunks)!=1: raise AssertionError('主题被拆分：'+alias)
            source=next(d for d in manifest["documents"] if d["id"]==alias)
            expected_text=(pack/source["file"]).read_text()
            if re.sub(r"\s+", "", expected_text)!=re.sub(r"\s+", "", chunks[0]["content"]):
                raise AssertionError("校正版正文未完整保留："+alias)
            item['chunks']=chunks;item['state']=state
            if json.loads(state['sourceMetadata'])!=item['metadata']: raise AssertionError('本地元数据不一致')
            save(root/'resources.json',resources)
            print('完整主题已就绪：'+alias,flush=True)
        unpublished=json_call(url+f'/api/kb/{kbid}/search',{'query':cases[0]['query']},token)['data']
        assert unpublished['retrievalStatus']=='NO_PUBLISHED_EVIDENCE'
        for item in resources['documents'].values():
            json_call(url+f'/api/kb/{kbid}/documents/'+item['docId']+'/governance/review',{'expectedRevision':1,'reviewStatus':'approved','reviewer':'isolated-engineering-check','reviewComment':'仅本轮工程验收，不构成专业医学审核或正式发布'},token)
        observations=[]
        for rerank,diversify in [(False,False),(True,False),(True,True)]:
            for case in cases:
                start=time.monotonic()
                result=json_call(url+f'/api/kb/{kbid}/search',{'query':case['query'],'topK':5,'rerank':rerank,'diversifyDocuments':diversify},token)['data']
                aliases={v['docId']:a for a,v in resources['documents'].items()}
                hits=[aliases[r['docId']] for r in result['results']]
                metadata_ok=all(r['metadata']['sourceMetadata']['reviewStatus']=='approved'
                                and all(r['metadata']['sourceMetadata'].get(k)==v for k,v in resources['documents'][aliases[r['docId']]]['metadata'].items())
                                for r in result['results'])
                observations.append({'id':case['id'],'rerank':rerank,'diversifyDocuments':diversify,'status':result['retrievalStatus'],
                    'hits':hits,'expected':case['expected'],'complete':set(case['expected'])<=set(hits),'metadataValid':metadata_ok,
                    'elapsedMs':round((time.monotonic()-start)*1000),'response':result})
                save(root/'observations.json',observations)
                print(case['id']+' '+str((rerank,diversify))+' '+result['retrievalStatus']+' '+str(hits),flush=True)
        # 元数据过滤必须在 Java 白名单内完成，不能搜索到别的人群/来源。
        filters={}
        for name,fields in [('table',{'contentTypes':['表格']}),('publisher',{'publisher':'不存在的发布机构'}),('population',{'populations':['儿童']})]:
            result=json_call(url+f'/api/kb/{kbid}/search',{'query':'运动','topK':5,**fields},token)['data'];filters[name]=result
        assert filters['publisher']['retrievalStatus']=='EMPTY' and filters['population']['retrievalStatus']=='EMPTY'
        assert all(r['metadata']['sourceMetadata']['contentType']=='表格' for r in filters['table']['results'])
        save(root/'filters.json',filters)
        # 只读回查本轮 dataset 内 meta_fields；不向既有 PoC 发写请求。
        req=Request(args.ragflow_url+'/api/v1/datasets/'+resources['datasetId']+'/documents?page_size=100',headers={'Authorization':'Bearer '+key})
        with urlopen(req,timeout=30) as res: remote=json.load(res)
        if remote.get('code')!=0: raise RuntimeError('远端回查失败')
        remote_docs=remote['data']['docs'];save(root/'remote-documents.json',remote_docs)
        assert len(remote_docs)==len(resources['documents'])
        for item in resources['documents'].values():
            assert any(d.get('meta_fields')==item['metadata'] for d in remote_docs)
        summary={'unpublishedBlocked':True,'metadataRoundTrip':True,'filterChecks':True,'cases':len(cases),
                 'requests':len(observations),'completeByConfiguration':{},'scope':'8个校对主题的定向回归；不是五份PDF全量泛化验收，也不包含模型回答质量'}
        for rerank,diversify in [(False,False),(True,False),(True,True)]:
            rows=[o for o in observations if o['rerank']==rerank and o['diversifyDocuments']==diversify]
            summary['completeByConfiguration'][str((rerank,diversify))]={'complete':sum(o['complete'] for o in rows),'total':len(rows),'unavailable':sum(o['status']=='UNAVAILABLE' for o in rows)}
        save(root/'summary.json',summary);print(json.dumps(summary,ensure_ascii=False),flush=True)
        if not all(o['complete'] and o['metadataValid'] for o in observations):
            raise AssertionError('定向验收存在失败，详情见 observations.json；不自动放宽门槛')

if __name__=='__main__':main()
