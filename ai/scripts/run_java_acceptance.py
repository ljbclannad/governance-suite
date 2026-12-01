#!/usr/bin/env python3
"""统一运行全新数据库上的 Java 持久化、启动、跨服务 HTTP 与进程强停恢复验收。"""
import argparse
import json
import os
import re
import shutil
import signal
import subprocess
import time
import uuid
import xml.etree.ElementTree as ET
from contextlib import ExitStack
from datetime import datetime, timezone
from pathlib import Path
from check_schema import check
from generate_init import AI_ROOT
from mysql_sandbox import MySqlSandbox

MODULES = ("knowledge-base-service", "user-profile-service", "vector-memory-service",
           "ai-chat-service", "doctor-assistant-agent")
SUITES = {"persistence": "MySqlAcceptanceTest", "application-smoke": "ApplicationSmokeTest",
          "knowledge-http": "KnowledgeHttpAcceptanceTest", "knowledge-recovery": None}


def selected_modules(suite, requested):
    allowed = (("knowledge-base-service",) if suite == "knowledge-recovery" else
               ("ai-chat-service", "doctor-assistant-agent") if suite == "knowledge-http" else MODULES)
    modules = list(dict.fromkeys(requested or allowed))
    if any(module not in allowed for module in modules):
        raise ValueError(f"{suite} 仅支持：{', '.join(allowed)}")
    return modules


def summarize_reports(directory, suffix=None):
    result = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0, "classes": [], "passed": False}
    invalid = []
    for report in sorted(Path(directory).glob("TEST-*.xml")):
        try:
            suite = ET.parse(report).getroot()
            cases = suite.findall("testcase")
            counts = {key: int(suite.get(key, "0")) for key in ("tests", "failures", "errors", "skipped")}
            observed = {"tests": len(cases), "failures": sum(c.find("failure") is not None for c in cases),
                        "errors": sum(c.find("error") is not None for c in cases),
                        "skipped": sum(c.find("skipped") is not None for c in cases)}
            if counts != observed:
                invalid.append(report.name + "：汇总与用例记录不一致")
            for key in counts:
                result[key] += counts[key]
            name = suite.get("name", "")
            if suffix:
                name = name.removesuffix("(" + suffix + ")").removesuffix("-" + suffix)
            result["classes"].append(name)
        except (ET.ParseError, ValueError):
            invalid.append(report.name + "：报告无效")
    result["reportErrors"] = invalid
    result["passed"] = result["tests"] > 0 and not invalid and not any(result[k] for k in ("failures", "errors", "skipped"))
    return result


def expected_classes(module, suite="persistence"):
    names = []
    test_suffix = SUITES[suite]
    for path in (AI_ROOT / module / "src/test/java").rglob("*" + test_suffix + ".java"):
        package = re.search(r"^package\s+([\w.]+);", path.read_text(), re.M)
        if package:
            names.append(package[1] + "." + path.stem)
    if not names:
        raise RuntimeError(f"{module} 未提供 {test_suffix}，不能报告验收通过")
    return names


def test_environment(sandbox):
    environment = {key: value for key, value in os.environ.items()
                   if key in {"PATH", "HOME", "JAVA_HOME", "MAVEN_HOME", "TMPDIR", "USER", "LOGNAME", "LANG", "LC_ALL"}}
    environment.update(sandbox.environment)
    environment["TZ"] = "UTC"
    return environment


def run_module(module, sandbox, timeout, suite="persistence", extra_environment=None):
    expected = expected_classes(module, suite)
    reports = sandbox.workspace / "reports" / module
    reports.mkdir(parents=True)
    log = sandbox.workspace / (module + ".log")
    suffix = "acceptance-" + uuid.uuid4().hex
    # 只继承构建必需环境，避免开发机上的真实模型密钥或业务连接进入测试进程。
    environment = test_environment(sandbox)
    environment.update(extra_environment or {})
    command = [shutil.which("mvn"), "-B", "-q", "-f", str(AI_ROOT / module / "pom.xml"),
               "-Dtest=*" + SUITES[suite], f"-Dsurefire.reportNameSuffix={suffix}",
               "-DfailIfNoTests=true", "-Duser.timezone=UTC", "-Dspring.cloud.bootstrap.enabled=false",
               "-Dspring.cloud.nacos.config.enabled=false", "-Dspring.cloud.nacos.discovery.enabled=false", "test"]
    started = time.monotonic()
    timed_out = False
    process = None
    with log.open("w") as output:
        try:
            process = subprocess.Popen(command, cwd=AI_ROOT.parent, env=environment, stdout=output,
                                       stderr=subprocess.STDOUT, start_new_session=True)
            process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
        finally:
            if process is not None and process.poll() is None:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    os.killpg(process.pid, signal.SIGKILL)
                    process.wait(timeout=5)
    # Surefire 的 reportsDirectory 没有命令行属性；使用受支持的唯一后缀取本轮报告，排除旧报告。
    for generated in (AI_ROOT / module / "target/surefire-reports").glob(f"TEST-*-{suffix}.xml"):
        shutil.copy2(generated, reports / generated.name)
    result = summarize_reports(reports, suffix)
    result.update(module=module, durationSeconds=round(time.monotonic() - started, 2), log=str(log),
                  reports=str(reports), exitCode=process.returncode, timedOut=timed_out)
    result["missingClasses"] = [name for name in expected if not any(
        actual == name or actual.startswith(name + "$") for actual in result["classes"])]
    result["passed"] = result["passed"] and process.returncode == 0 and not timed_out and not result["missingClasses"]
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", choices=SUITES, default="persistence", help="persistence：持久化验收（默认）；application-smoke：启动冒烟；knowledge-http：跨服务 HTTP；knowledge-recovery：真实进程强停恢复")
    parser.add_argument("--module", action="append", choices=MODULES, help="仅运行指定模块；默认运行该验收类别全部模块")
    parser.add_argument("--timeout-seconds", type=int, default=600, help="每模块 Maven 超时秒数，默认 600")
    args = parser.parse_args()
    if args.timeout_seconds < 1:
        parser.error("timeout-seconds 必须大于 0")
    try:
        modules = selected_modules(args.suite, args.module)
    except ValueError as error:
        parser.error(str(error))
    if not shutil.which("mvn"):
        raise SystemExit("需要本机已有 Maven，不自动安装")
    check()
    if args.suite != "knowledge-recovery":
        for module in modules:
            expected_classes(module, args.suite)
    summary = {"startedAt": datetime.now(timezone.utc).isoformat(), "passed": False, "modules": [],
               "suite": args.suite,
               "scope": ("真实 Java SIGKILL + 原数据库/原件目录重启 + 独立 RAGFlow 替身；不包含 PoC 或真实远端"
                         if args.suite == "knowledge-recovery" else
                         "全新 MySQL + 患者/医生到真实知识库 HTTP + RAGFlow 替身；不包含 PoC 或真实模型"
                         if args.suite == "knowledge-http" else
                         "全新 MySQL + 完整 Spring Boot 装配、HTTP 健康与正常关闭；外部边界替身，不包含跨服务联调、PoC 或真实模型"
                         if args.suite == "application-smoke" else
                         "全新 MySQL + Java Service/Mapper + 本地 RAGFlow 替身，不包含 PoC 或真实模型")}
    with MySqlSandbox(tcp=True) as sandbox:
        report = sandbox.workspace / "summary.json"
        try:
            sandbox.initialize(AI_ROOT / "init-databases.sql")
            summary["mysqlVersion"] = sandbox.execute("SELECT VERSION();").stdout.strip()
            from verify_mysql import validate_initialized
            validate_initialized(sandbox)
            summary["sqlPassed"] = True
            print(f"隔离数据库已初始化，MySQL {summary['mysqlVersion']}；报告目录：{sandbox.workspace}", flush=True)
            with ExitStack() as dependencies:
                extra_environment = {}
                if args.suite == "knowledge-http":
                    from knowledge_http_fixture import KnowledgeHttpFixture
                    print("正在启动隔离知识库与 RAGFlow HTTP 替身", flush=True)
                    fixture = dependencies.enter_context(KnowledgeHttpFixture(sandbox, test_environment(sandbox)))
                    extra_environment["AI_TEST_KB_FIXTURE_FILE"] = str(fixture.ready_file)
                    summary["knowledgeFixture"] = {"log": str(fixture.log), "baseUrl": fixture.info["baseUrl"]}
                for module in modules:
                    print(f"正在验收 {module}", flush=True)
                    if args.suite == "knowledge-recovery":
                        from knowledge_process_recovery import run_recovery
                        result = run_recovery(sandbox, test_environment(sandbox))
                    else:
                        result = run_module(module, sandbox, args.timeout_seconds, args.suite, extra_environment)
                    summary["modules"].append(result)
                    report.write_text(json.dumps(summary, ensure_ascii=False, indent=2))
                    print(f"{module}：{'通过' if result['passed'] else '失败'}，测试 {result['tests']}，"
                          f"失败 {result['failures']}，错误 {result['errors']}，跳过 {result['skipped']}；报告 {result['reports']}", flush=True)
            if args.suite == "knowledge-http":
                summary["knowledgeFixture"]["closedNormally"] = True
            summary["passed"] = all(result["passed"] for result in summary["modules"])
        except Exception as error:
            summary["passed"] = False
            summary["error"] = str(error)
        finally:
            summary["finishedAt"] = datetime.now(timezone.utc).isoformat()
            report.write_text(json.dumps(summary, ensure_ascii=False, indent=2))
    print(f"验收{'通过' if summary['passed'] else '失败'}；隔离 MySQL 已关闭；汇总：{report}", flush=True)
    return 0 if summary["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
