"""真实链路隔离进程与透明录制转发；不缓存、替换或伪造依赖响应。"""
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.error import HTTPError
from urllib.request import Request, urlopen

AI = Path(__file__).resolve().parent.parent


def read_request_body(stream, headers):
    """Spring RestClient 可能发送 chunked body，转发时必须保留完整请求。"""
    if headers.get('Transfer-Encoding', '').lower() != 'chunked':
        return stream.read(int(headers.get('Content-Length', 0)))
    parts=[]
    while True:
        size=int(stream.readline().split(b';',1)[0].strip(),16)
        if size == 0:
            while stream.readline() not in (b'\r\n', b'\n', b''): pass
            return b''.join(parts)
        part=stream.read(size)
        if len(part)!=size or stream.read(2)!=b'\r\n':
            raise ValueError('不完整的 chunked 请求')
        parts.append(part)


def ragflow_key():
    if os.environ.get('RAGFLOW_API_KEY'):
        return os.environ['RAGFLOW_API_KEY']
    lines = [line for line in (Path.home() / '.zshrc').read_text().splitlines()
             if line.startswith('export RAGFLOW_API_KEY=')]
    if len(lines) != 1:
        raise ValueError('RAGFlow 凭据赋值必须唯一')
    tokens = shlex.split(lines[0])
    if len(tokens) != 2 or not tokens[1].startswith('RAGFLOW_API_KEY='):
        raise ValueError('RAGFlow 凭据必须为单行字面赋值')
    value = tokens[1].partition('=')[2]
    if not value or '$' in value or '`' in value:
        raise ValueError('RAGFlow 凭据必须是非空字面量，不执行 shell 配置')
    return value


class RecordingProxy:
    def __init__(self, upstream, key, directory, kind):
        self.upstream, self.key, self.directory, self.kind = upstream, key, directory, kind
        self.records, self.owned = [], set()
        self.lock = threading.Lock()
        self.label = 'setup'
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *unused):
                pass

            def do_GET(self): self.forward()
            def do_POST(self): self.forward()
            def do_PUT(self): self.forward()
            def do_DELETE(self): self.forward()

            def forward(self):
                label = owner.label
                body = read_request_body(self.rfile,self.headers)
                try:
                    request_json = json.loads(body) if body else None
                except (ValueError, UnicodeDecodeError):
                    request_json = {'multipartBytes': len(body)}
                if not owner.allowed(self.command, self.path, request_json):
                    self.send_error(403, 'isolated-resource-guard')
                    return
                headers = {k: v for k, v in self.headers.items()
                           if k.lower() in ('content-type', 'accept', 'x-kb-service-token')}
                if owner.key:
                    headers['Authorization'] = 'Bearer ' + owner.key
                started = time.monotonic()
                status, content_type, response_body = 502, 'application/json', b'{}'
                try:
                    try:
                        response = urlopen(Request(owner.upstream + self.path, data=body if body else None,
                                                   headers=headers, method=self.command), timeout=65)
                    except HTTPError as error:
                        response = error
                    with response:
                        status = response.status
                        content_type = response.headers.get('Content-Type', 'application/json')
                        response_body = response.read()
                    try:
                        parsed = json.loads(response_body)
                    except (ValueError, UnicodeDecodeError):
                        parsed = response_body.decode('utf-8', errors='replace')
                    if owner.kind == 'ragflow' and self.command == 'POST' and self.path == '/api/v1/datasets':
                        if isinstance(parsed, dict) and parsed.get('code') == 0:
                            owner.owned.add(parsed['data']['id'])
                    with owner.lock:
                        record = {'label': label, 'method': self.command, 'path': self.path,
                                  'request': request_json, 'status': status, 'response': parsed,
                                  'latencyMs': round((time.monotonic() - started) * 1000)}
                        owner.records.append(record)
                        (owner.directory / (owner.kind + '-trace.json')).write_text(json.dumps(owner.records, ensure_ascii=False, indent=2))
                except OSError as error:
                    # 即便上游未返回，也保留调用尝试；只记录异常类型，避免错误串含凭据。
                    with owner.lock:
                        owner.records.append({'label':label,'method':self.command,'path':self.path,
                                              'request':request_json,'status':status,'response':None,
                                              'error':type(error).__name__,
                                              'latencyMs':round((time.monotonic()-started)*1000)})
                        (owner.directory/(owner.kind+'-trace.json')).write_text(json.dumps(owner.records,ensure_ascii=False,indent=2))
                self.send_response(status)
                self.send_header('Content-Type', content_type)
                self.send_header('Content-Length', str(len(response_body)))
                self.end_headers()
                try:
                    self.wfile.write(response_body)
                except (BrokenPipeError, ConnectionResetError):
                    pass

        self.server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base_url = 'http://127.0.0.1:' + str(self.server.server_port)

    def allowed(self, method, path, body):
        if self.kind != 'ragflow':
            return (self.kind == 'model' and method == 'POST' and path == '/v1/chat/completions') \
                or (self.kind == 'knowledge' and method == 'POST' and path.endswith('/search'))
        if method == 'GET':
            return True
        if method == 'POST' and path == '/api/v1/datasets':
            return len(self.owned) == 0 and isinstance(body, dict) and body.get('name', '').startswith('kb_')
        if method == 'POST' and path == '/api/v1/retrieval':
            return bool(body.get('dataset_ids')) and set(body['dataset_ids']).issubset(self.owned)
        match = re.fullmatch(r'/api/v1/datasets/([a-zA-Z0-9]+)/(?:(?:documents)|(?:chunks))', path)
        return method == 'POST' and bool(match) and match[1] in self.owned

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)


class JavaProcess:
    def __init__(self, module, main, env, directory, label, ready):
        self.process, self.output = None, None
        cpfile = directory / (label + '-classpath.txt')
        with (directory / (label + '-build.log')).open('w') as log:
            subprocess.run(['mvn', '-q', '-f', str(AI / module / 'pom.xml'), '-DskipTests', 'test-compile',
                            'dependency:build-classpath', '-Dmdep.includeScope=test', '-Dmdep.outputFile=' + str(cpfile)],
                           cwd=AI.parent, env=env, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=180)
        cp = os.pathsep.join([str(AI / module / 'target/test-classes'), str(AI / module / 'target/classes'), cpfile.read_text().strip()])
        self.output = (directory / (label + '.log')).open('w')
        self.process = subprocess.Popen(['java', '-Dspring.cloud.bootstrap.enabled=false',
                                        '-Dspring.cloud.nacos.config.enabled=false', '-Dspring.cloud.nacos.discovery.enabled=false',
                                        '-cp', cp, main], cwd=AI.parent, env=env, stdin=subprocess.PIPE,
                                       stdout=self.output, stderr=subprocess.STDOUT, text=True)
        try:
            deadline = time.monotonic() + 90
            while not ready.exists():
                if self.process.poll() is not None or time.monotonic() > deadline:
                    raise RuntimeError(label + ' 未就绪，查看本轮日志')
                time.sleep(.2)
            self.info = json.loads(ready.read_text())
        except BaseException:
            self.close()
            raise

    def close(self):
        if self.process and self.process.poll() is None:
            try:
                self.process.stdin.write('stop\n')
                self.process.stdin.flush()
                self.process.wait(timeout=20)
            except (BrokenPipeError, subprocess.TimeoutExpired):
                self.process.terminate()
                self.process.wait(timeout=15)
        if self.output:
            self.output.close()
