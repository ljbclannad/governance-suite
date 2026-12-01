"""管理本轮知识库应用与 RAGFlow 替身进程；只使用临时目录和本机随机端口。"""
import json
import os
import shutil
import signal
import subprocess
import time
from pathlib import Path
from urllib.parse import urlparse
from generate_init import AI_ROOT


def read_fixture(path):
    data = json.loads(Path(path).read_text())
    if data.get("schemaVersion") != 1:
        raise RuntimeError("知识库就绪文件版本无效")
    for field in ("baseUrl", "controlUrl"):
        url = urlparse(data.get(field, ""))
        if url.scheme != "http" or url.hostname != "127.0.0.1" or not url.port or url.username or url.password:
            raise RuntimeError("知识库验收只允许本机随机端口")
    if any(not isinstance(data.get(key), str) or not data[key].strip() for key in ("serviceToken", "controlToken")):
        raise RuntimeError("知识库就绪文件缺少临时凭据")
    for name in ("patient", "doctor"):
        dataset = data.get("datasets", {}).get(name, {})
        if not dataset.get("kbId") or not dataset.get("docId") or not isinstance(dataset.get("revision"), int):
            raise RuntimeError("知识库就绪文件缺少合成数据身份")
    return data


def stop_process(process):
    """仅终止当前脚本创建的进程组，保留日志和数据。"""
    if process is None or process.poll() is not None:
        return
    os.killpg(process.pid, signal.SIGTERM)
    try:
        process.wait(timeout=10)
    except subprocess.TimeoutExpired:
        os.killpg(process.pid, signal.SIGKILL)
        process.wait(timeout=5)


class KnowledgeHttpFixture:
    def __init__(self, sandbox, environment):
        self.workspace = sandbox.workspace
        self.environment = dict(environment)
        self.ready_file = self.workspace / "knowledge-fixture.json"
        self.log = self.workspace / "knowledge-fixture.log"
        self.process = None
        self.output = None
        self.info = None

    def __enter__(self):
        classpath = self.workspace / "knowledge-classpath.txt"
        module = AI_ROOT / "knowledge-base-service"
        command = [shutil.which("mvn"), "-B", "-q", "-f", str(module / "pom.xml"),
                   "-DskipTests", "test-compile", "dependency:build-classpath",
                   "-Dmdep.includeScope=test", "-Dmdep.outputFile=" + str(classpath)]
        try:
            with (self.workspace / "knowledge-fixture-build.log").open("w") as output:
                build = subprocess.Popen(command, cwd=AI_ROOT.parent, env=self.environment,
                                         stdout=output, stderr=subprocess.STDOUT, start_new_session=True)
                try:
                    if build.wait(timeout=180) != 0:
                        raise RuntimeError("知识库验收环境编译失败，查看 knowledge-fixture-build.log")
                finally:
                    stop_process(build)
            self.environment["AI_TEST_KB_FIXTURE_READY_FILE"] = str(self.ready_file)
            self.output = self.log.open("w")
            java = Path(self.environment["JAVA_HOME"]) / "bin/java" if self.environment.get("JAVA_HOME") else shutil.which("java")
            if not java:
                raise RuntimeError("需要本机已有 Java 17，不自动安装")
            cp = os.pathsep.join([str(module / "target/test-classes"), str(module / "target/classes"), classpath.read_text().strip()])
            self.process = subprocess.Popen([str(java), "-Duser.timezone=UTC", "-Dspring.cloud.bootstrap.enabled=false",
                                             "-Dspring.cloud.nacos.config.enabled=false", "-Dspring.cloud.nacos.discovery.enabled=false",
                                             "-cp", cp, "com.lx.governance.knowledgebase.ragflow.KnowledgeBaseHttpFixtureMain"],
                                            cwd=AI_ROOT.parent, env=self.environment, stdin=subprocess.PIPE,
                                            stdout=self.output, stderr=subprocess.STDOUT, text=True, start_new_session=True)
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline:
                if self.process.poll() is not None:
                    raise RuntimeError("知识库验收环境提前退出，查看 knowledge-fixture.log")
                if self.ready_file.exists():
                    self.info = read_fixture(self.ready_file)
                    return self
                time.sleep(0.2)
            raise RuntimeError("知识库验收环境未在 90 秒内就绪，查看 knowledge-fixture.log")
        except BaseException:
            stop_process(self.process)
            if self.output:
                self.output.close()
            raise

    def __exit__(self, error_type, error, traceback):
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
        if not graceful and error_type is None:
            raise RuntimeError("知识库验收进程未正常关闭，查看 knowledge-fixture.log")
