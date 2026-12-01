"""以真实 SIGKILL 验证知识库进程恢复；RAGFlow 替身和 MySQL 独立存活。"""
import hashlib
import json
import os
import secrets
import shutil
import signal
import subprocess
import time
import uuid
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import Request, urlopen
from generate_init import AI_ROOT
from knowledge_http_fixture import stop_process


def assert_crash_proof(old_pid, new_pid, exit_code):
    if exit_code != -signal.SIGKILL:
        raise RuntimeError("必须取得被测 Java 进程的 SIGKILL 退出证据")
    if old_pid <= 0 or new_pid <= 0 or old_pid == new_pid:
        raise RuntimeError("恢复必须由新的 Java 进程完成")


def assert_remote_unique(stats):
    expected = {"datasetCount": 1, "documentCount": 1, "createCalls": 1, "uploadCalls": 1, "parseCalls": 1}
    if any(stats.get(key) != value for key, value in expected.items()):
        raise RuntimeError("远端对象或写入次数不符合单次要求，可能重复或未完成：" + str(stats))


def request_json(url, method="GET", body=None, headers=None, content_type=None):
    parsed = urlparse(url)
    if parsed.scheme != "http" or parsed.hostname != "127.0.0.1" or not parsed.port:
        raise RuntimeError("进程恢复验收仅访问本机随机端口")
    request_headers = dict(headers or {})
    if body is not None:
        if not isinstance(body, bytes):
            body = json.dumps(body, ensure_ascii=False).encode()
        request_headers["Content-Type"] = content_type or "application/json"
    try:
        with urlopen(Request(url, body, request_headers, method=method), timeout=5) as response:
            data = json.load(response)
    except HTTPError as error:
        raise RuntimeError(f"验收 HTTP 返回 {error.code}：{parsed.path}") from None
    if data.get("success") is False:
        raise RuntimeError("业务接口失败：" + str(data.get("code")))
    return data


def wait_for(description, probe, timeout=35):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = probe()
        if result:
            return result
        time.sleep(0.15)
    raise RuntimeError("等待超时：" + description)


def compile_classpath(workspace, environment):
    module = AI_ROOT / "knowledge-base-service"
    cp = workspace / "recovery-classpath.txt"
    command = [shutil.which("mvn"), "-B", "-q", "-f", str(module / "pom.xml"), "-DskipTests",
               "test-compile", "dependency:build-classpath", "-Dmdep.includeScope=test", "-Dmdep.outputFile=" + str(cp)]
    with (workspace / "recovery-build.log").open("w") as log:
        process = subprocess.Popen(command, cwd=AI_ROOT.parent, env=environment,
                                   stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
        try:
            if process.wait(timeout=180) != 0:
                raise RuntimeError("恢复验收编译失败，查看 recovery-build.log")
        finally:
            stop_process(process)
    return os.pathsep.join([str(module / "target/test-classes"), str(module / "target/classes"), cp.read_text().strip()])


class JavaProcess:
    def __init__(self, workspace, label, main_class, classpath, environment, ready_key):
        self.ready_file = workspace / (label + "-ready.json")
        self.log_path = workspace / (label + ".log")
        self.output = self.log_path.open("w")
        env = {**environment, ready_key: str(self.ready_file)}
        java = str(Path(env["JAVA_HOME"]) / "bin/java") if env.get("JAVA_HOME") else shutil.which("java")
        self.process = None
        self.killed = False
        self.closed = False
        try:
            self.process = subprocess.Popen([java, "-Duser.timezone=UTC", "-Dspring.cloud.bootstrap.enabled=false",
                                             "-Dspring.cloud.nacos.config.enabled=false", "-Dspring.cloud.nacos.discovery.enabled=false",
                                             "-cp", classpath, "com.lx.governance.knowledgebase.ragflow." + main_class],
                                            cwd=AI_ROOT.parent, env=env, stdin=subprocess.PIPE,
                                            stdout=self.output, stderr=subprocess.STDOUT, text=True, start_new_session=True)
            self.info = wait_for(label + " 就绪", self._read_ready, 60)
            if self.info.get("schemaVersion") != 1:
                raise RuntimeError("进程就绪协议版本错误")
            if self.info.get("pid", self.process.pid) != self.process.pid:
                raise RuntimeError("就绪文件 PID 与本轮 Java 子进程不一致")
        except BaseException:
            stop_process(self.process)
            self.output.close()
            raise

    def _read_ready(self):
        if self.process.poll() is not None:
            raise RuntimeError("验收 Java 进程提前退出：" + self.log_path.name)
        return json.loads(self.ready_file.read_text()) if self.ready_file.exists() else None

    def kill_for_recovery(self):
        if self.process.poll() is not None:
            raise RuntimeError("被测 Java 进程已退出，不能伪造强停")
        self.process.kill()  # 仅向本轮 Popen 启动的 Java PID 发送 SIGKILL。
        code = self.process.wait(timeout=10)
        self.killed = True
        self.closed = True
        self.process.stdin.close()
        self.output.close()
        return code

    def close(self):
        if self.closed:
            return
        graceful = False
        try:
            if self.process.poll() is None:
                self.process.stdin.write("stop\n")
                self.process.stdin.flush()
                self.process.stdin.close()
                graceful = self.process.wait(timeout=20) == 0
        except (BrokenPipeError, subprocess.TimeoutExpired):
            pass
        finally:
            stop_process(self.process)
            self.output.close()
            self.closed = True
        if not graceful:
            raise RuntimeError("验收 Java 进程未正常关闭：" + self.log_path.name)


class RecoveryScenario:
    def __init__(self, workspace, classpath, environment, fixture):
        self.workspace, self.classpath, self.fixture = workspace, classpath, fixture
        self.storage = workspace / "originals"
        self.storage.mkdir()
        self.environment = {**environment, "KB_SERVICE_TOKEN": secrets.token_hex(24),
                            "AI_TEST_RAGFLOW_CRASH_FILE": str(fixture.ready_file),
                            "AI_TEST_KB_RECOVERY_STORAGE_PATH": str(self.storage)}
        self.headers = {"X-KB-Service-Token": self.environment["KB_SERVICE_TOKEN"]}
        self.control_headers = {"X-Fixture-Control-Token": fixture.info["controlToken"]}
        self.app = None
        self.sequence = 0

    def start(self, label):
        self.sequence += 1
        self.app = JavaProcess(self.workspace, f"kb-{self.sequence}-{label}", "KnowledgeBaseRecoveryProcessMain",
                               self.classpath, self.environment, "AI_TEST_KB_RECOVERY_READY_FILE")
        health = request_json(self.app.info["baseUrl"] + "/actuator/health")
        if health.get("status") != "UP":
            raise RuntimeError("恢复应用健康检查未通过")
        return self.app

    def api(self, path, method="GET", body=None, content_type=None):
        return request_json(self.app.info["baseUrl"] + path, method, body, self.headers, content_type).get("data")

    def control(self, **body):
        return request_json(self.fixture.info["controlUrl"], "POST", body, self.control_headers)

    def status(self):
        if self.fixture.process.poll() is not None:
            raise RuntimeError("独立 RAGFlow 替身进程意外退出")
        return request_json(self.fixture.info["statusUrl"], headers=self.control_headers)

    def upload(self, kb, content):
        boundary = "recovery-" + uuid.uuid4().hex
        fields = {"title": "合成进程恢复资料", "tags": "source_type:guideline", "businessDomain": "medical",
                  "source": "合成恢复验收", "trustLevel": "HIGH", "applicableScope": "patient_education,doctor_assistant"}
        parts = [f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'
                 for key, value in fields.items()]
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="file"; filename="synthetic.txt"\r\n'
                     f'Content-Type: text/plain; charset=UTF-8\r\n\r\n{content}\r\n--{boundary}--\r\n')
        return self.api(f"/api/kb/{kb}/documents", "POST", "".join(parts).encode(),
                        "multipart/form-data; boundary=" + boundary)["docId"]

    def run(self, name, stage, hidden=False):
        proof = {"name": name, "stage": stage, "passed": False, "storagePath": str(self.storage)}
        try:
            self.start(name + "-before")
            if stage == "CREATE":
                self.control(action="arm", stage=stage)
            kb = self.api("/api/kb", "POST", {"requestKey": uuid.uuid4().hex, "name": "合成恢复-" + name})["kbId"]
            proof["kbId"] = kb
            content = "SYNTHETIC_RECOVERY_" + name + "：仅供进程恢复验收，不是医疗建议。"
            doc = None
            if stage != "CREATE":
                wait_for("知识库绑定", lambda: self.api("/api/kb/" + kb).get("syncStatus") == "READY")
                self.control(action="arm", stage=stage, kbId=kb)
                doc = self.upload(kb, content)
            barrier = wait_for("远端已接受但未返回响应", lambda: self._barrier(stage, kb))
            operation = "CREATE" if stage == "CREATE" else "INGEST"
            job = next(j for j in self.api(f"/api/kb/{kb}/sync-jobs") if j["operation"] == operation)
            if job["status"] != "PENDING" or job["phase"] != stage + "_SENT":
                raise RuntimeError("未在目标持久化阶段强停：" + str(job))
            if stage in ("CREATE", "UPLOAD") and job.get("remoteId") is not None:
                raise RuntimeError("远端身份已绑定，未覆盖丢失响应窗口")
            old_pid = self.app.process.pid
            proof.update(beforeKillJob=job, barrier=barrier, killedPid=old_pid,
                         remoteBeforeKill=self.status()["datasets"][kb])
            code = self.app.kill_for_recovery()
            proof["exitCode"] = code
            self.control(action="release")
            if hidden:
                self.control(action="visibility", kbId=kb, documentsVisible=False)
            self.start(name + "-after")
            proof["restartedPid"] = self.app.process.pid
            assert_crash_proof(old_pid, self.app.process.pid, code)
            if hidden:
                attention = wait_for("不确定结果转人工核对", lambda: self._attention(kb, job["id"]))
                if attention.get("errorCode") != "UPLOAD_RESULT_UNCERTAIN":
                    raise RuntimeError("不确定上传错误语义不符：" + str(attention))
                if self.status()["datasets"][kb]["uploadCalls"] != 1:
                    raise RuntimeError("远端不可见时发生重复上传")
                proof["attentionJob"] = attention
                self.control(action="visibility", kbId=kb, documentsVisible=True)
                self.api(f"/api/kb/{kb}/sync-jobs/{job['id']}/retry", "POST")
                proof["recoveryMode"] = "公开普通 retry，仅核对远端身份；未确认远端不存在"
            else:
                proof["recoveryMode"] = "重启后后台 worker 自动恢复，无 retry 请求"
            if stage == "CREATE":
                wait_for("建库自动恢复", lambda: self.api("/api/kb/" + kb).get("syncStatus") == "READY")
                doc = self.upload(kb, content)
            proof["docId"] = doc
            document = wait_for("解析恢复完成", lambda: self._ready_document(kb, doc))
            if document.get("contentHash") != hashlib.sha256(content.encode()).hexdigest():
                raise RuntimeError("恢复后的原件摘要不一致")
            if document.get("revision") != 1 or document.get("indexRevision") != 1:
                raise RuntimeError("恢复后的修订不一致")
            chunks = self.api(f"/api/kb/{kb}/documents/{doc}/chunks")
            if len(chunks) != 1 or content not in chunks[0].get("content", ""):
                raise RuntimeError("恢复后的片段缺失、重复或内容不符")
            jobs = self.api(f"/api/kb/{kb}/sync-jobs")
            if len(jobs) != 2 or any(j["status"] != "DONE" for j in jobs):
                raise RuntimeError("同步任务没有完整结束或出现重复任务")
            search = {"query": content, "topK": 3, "rerank": False, "useRewrite": False}
            pending = self.api(f"/api/kb/{kb}/search", "POST", search)
            if pending.get("retrievalStatus") != "NO_PUBLISHED_EVIDENCE" or pending.get("results"):
                raise RuntimeError("恢复过程绕过了审核发布")
            self.api(f"/api/kb/{kb}/documents/{doc}/governance/review", "POST",
                     {"expectedRevision": 1, "reviewStatus": "approved", "reviewer": "合成恢复验收"})
            hit = self.api(f"/api/kb/{kb}/search", "POST", search)
            if hit.get("retrievalStatus") != "HIT" or not any(content in r.get("content", "") for r in hit.get("results", [])):
                raise RuntimeError("恢复后审核通过仍无法检索对应证据")
            proof.update(completedJobs=jobs, remoteAfterRecovery=self.status()["datasets"][kb])
            assert_remote_unique(proof["remoteAfterRecovery"])
            self.app.close()
            self.app = None
            self.start(name + "-completed-restart")
            # 再次启动由真实调度器处理，完成任务不得重新提交远端写入。
            time.sleep(0.6)
            assert_remote_unique(self.status()["datasets"][kb])
            published = self.api(f"/api/kb/{kb}/documents/{doc}")
            if (published.get("status") != "ACTIVE" or published.get("reviewStatus") != "approved"
                    or published.get("indexRevision") != 1):
                raise RuntimeError("已审核证据在再次重启后未保持发布状态")
            proof.update(finalPid=self.app.process.pid, publishedDocument=published,
                         remoteAfterSecondRestart=self.status()["datasets"][kb], passed=True)
            return proof
        except Exception as error:
            proof.update(passed=False, error=str(error))
            raise
        finally:
            try:
                if self.app is not None:
                    self.app.close()
                    self.app = None
            except Exception as error:
                proof.update(passed=False, closeError=str(error))
                raise
            finally:
                (self.workspace / (name + "-proof.json")).write_text(json.dumps(proof, ensure_ascii=False, indent=2))

    def _barrier(self, stage, kb):
        barrier = self.status().get("barrier")
        return barrier if barrier and barrier.get("hit") and barrier.get("stage") == stage and barrier.get("kbId") == kb else None

    def _attention(self, kb, job_id):
        return next((j for j in self.api(f"/api/kb/{kb}/sync-jobs") if j["id"] == job_id and j["status"] == "ATTENTION"), None)

    def _ready_document(self, kb, doc):
        document = self.api(f"/api/kb/{kb}/documents/{doc}")
        return document if document.get("status") == "READY" and document.get("indexRevision") == document.get("revision") else None


def run_recovery(sandbox, environment):
    workspace = sandbox.workspace / "process-recovery"
    workspace.mkdir()
    result = {"module": "knowledge-base-service", "tests": 0, "failures": 0, "errors": 0, "skipped": 0,
              "passed": False, "cases": [], "reports": str(workspace)}
    fixture = None
    started = time.monotonic()
    try:
        classpath = compile_classpath(workspace, environment)
        fixture = JavaProcess(workspace, "ragflow", "RagflowCrashFixtureMain", classpath,
                              environment, "AI_TEST_RAGFLOW_CRASH_READY_FILE")
        result["ragflowPid"] = fixture.process.pid
        scenario = RecoveryScenario(workspace, classpath, environment, fixture)
        for name, stage, hidden in (("create-ack-lost", "CREATE", False), ("upload-ack-lost", "UPLOAD", False),
                                    ("parse-ack-lost", "PARSE", False), ("upload-not-visible", "UPLOAD", True)):
            print("正在验证进程强停：" + name, flush=True)
            result["tests"] += 1
            result["cases"].append(scenario.run(name, stage, hidden))
            print(name + "：通过，远端建库/上传/解析各 1 次", flush=True)
        result["passed"] = len(result["cases"]) == 4
    except Exception as error:
        result.update(passed=False, errors=1, error=str(error))
        result["skipped"] = 4 - result["tests"]
    finally:
        if fixture is not None:
            try:
                fixture.close()
                result["fixtureClosedNormally"] = True
            except Exception as error:
                result.update(passed=False, errors=1, shutdownError=str(error))
        result["durationSeconds"] = round(time.monotonic() - started, 2)
        (workspace / "summary.json").write_text(json.dumps(result, ensure_ascii=False, indent=2))
    return result
