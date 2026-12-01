"""本机临时 MySQL：只管理自己创建的数据目录与进程，不读取业务连接配置。"""
import json
import os
import secrets
import shutil
import socket
import subprocess
import tempfile
import time
from pathlib import Path


class MySqlSandbox:
    def __init__(self, tcp=False):
        self.tcp = tcp
        self.process = None
        self.workspace = Path(tempfile.mkdtemp(prefix="ai-java-acceptance-"))
        self.socket = self.workspace / "mysql.sock"
        self.binaries = {name: shutil.which(name) for name in ("mysqld", "mysql", "mysqladmin")}
        if not all(self.binaries.values()):
            raise RuntimeError("需要本机已有 mysqld、mysql、mysqladmin；不自动安装或连接其他数据库")
        self.port = None
        self.environment = {}

    def __enter__(self):
        data = self.workspace / "data"
        data.mkdir()
        try:
            subprocess.run([self.binaries["mysqld"], "--no-defaults", "--initialize-insecure",
                            f"--datadir={data}", f"--log-error={self.workspace / 'init.log'}"], check=True, timeout=60)
            arguments = [self.binaries["mysqld"], "--no-defaults", f"--datadir={data}",
                         f"--socket={self.socket}", f"--pid-file={self.workspace / 'mysql.pid'}",
                         f"--log-error={self.workspace / 'server.log'}", "--mysqlx=0"]
            if self.tcp:
                with socket.socket() as reservation:
                    reservation.bind(("127.0.0.1", 0))
                    self.port = reservation.getsockname()[1]
                arguments += ["--bind-address=127.0.0.1", f"--port={self.port}", "--skip-name-resolve"]
            else:
                arguments += ["--skip-networking"]
            self.process = subprocess.Popen(arguments, env={**os.environ, "TZ": "UTC"})
            deadline = time.monotonic() + 30
            while time.monotonic() < deadline:
                if self.process.poll() is not None:
                    raise RuntimeError(f"隔离 MySQL 启动失败，查看 {self.workspace / 'server.log'}")
                if self.socket.exists() and self.execute("SELECT 1;", check=False).returncode == 0:
                    return self
                time.sleep(0.2)
            raise RuntimeError("隔离 MySQL 未在 30 秒内就绪")
        except BaseException:
            self.close()
            raise

    def execute(self, sql, check=True):
        result = subprocess.run([self.binaries["mysql"], "--no-defaults", "--protocol=SOCKET",
                                 f"--socket={self.socket}", "-uroot", "--default-character-set=utf8mb4",
                                 "--batch", "--skip-column-names"], input=sql, text=True,
                                capture_output=True, timeout=30)
        if check and result.returncode:
            raise RuntimeError(result.stderr)
        return result

    def initialize(self, source):
        self.execute(Path(source).read_text())
        if self.tcp:
            # 新实例中的临时账户；只授权本次生成的两个测试库。
            password = secrets.token_hex(24)
            self.execute(f"CREATE USER 'ai_acceptance'@'127.0.0.1' IDENTIFIED BY '{password}';"
                         "GRANT ALL ON governance.* TO 'ai_acceptance'@'127.0.0.1';"
                         "GRANT ALL ON doctor_assistant.* TO 'ai_acceptance'@'127.0.0.1';")
            prefix = f"jdbc:mysql://127.0.0.1:{self.port}/"
            options = "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"
            self.environment = {
                "AI_TEST_MYSQL_ENABLED": "true",
                "AI_TEST_MYSQL_URL": prefix + "governance" + options,
                "AI_TEST_DOCTOR_MYSQL_URL": prefix + "doctor_assistant" + options,
                "AI_TEST_MYSQL_USERNAME": "ai_acceptance",
                "AI_TEST_MYSQL_PASSWORD": password,
            }
            env_file = self.workspace / "private-test-env.json"
            with open(env_file, "w", opener=lambda path, flags: os.open(path, flags, 0o600)) as stream:
                json.dump(self.environment, stream)
        return self

    def close(self):
        if self.process is None or self.process.poll() is not None:
            return
        try:
            subprocess.run([self.binaries["mysqladmin"], "--no-defaults", "--protocol=SOCKET",
                            f"--socket={self.socket}", "-uroot", "shutdown"], capture_output=True, timeout=10)
        except subprocess.TimeoutExpired:
            pass
        finally:
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.process.terminate()
                self.process.wait(timeout=10)

    def __exit__(self, *unused):
        self.close()
