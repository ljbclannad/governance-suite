"""验收报告必须拒绝跳过或空运行，避免依赖环境缺失时出现假通过。"""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from run_java_acceptance import summarize_reports, expected_classes, selected_modules


class AcceptanceReportsTest(unittest.TestCase):
    def test_recovery_only_targets_the_knowledge_process(self):
        self.assertEqual(["knowledge-base-service"], selected_modules("knowledge-recovery", None))
        with self.assertRaisesRegex(ValueError, "knowledge-recovery"):
            selected_modules("knowledge-recovery", ["ai-chat-service"])

    def test_knowledge_http_runs_consumers_and_rejects_unrelated_modules(self):
        self.assertEqual(["ai-chat-service", "doctor-assistant-agent"], selected_modules("knowledge-http", None))
        with self.assertRaisesRegex(ValueError, "knowledge-http"):
            selected_modules("knowledge-http", ["user-profile-service"])

    def test_application_smoke_requires_its_own_tests(self):
        with tempfile.TemporaryDirectory() as directory:
            sources = Path(directory) / "sample/src/test/java"
            sources.mkdir(parents=True)
            (sources / "DataMySqlAcceptanceTest.java").write_text("package example; class DataMySqlAcceptanceTest {}")
            with patch("run_java_acceptance.AI_ROOT", Path(directory)):
                with self.assertRaisesRegex(RuntimeError, "ApplicationSmokeTest"):
                    expected_classes("sample", "application-smoke")
                (sources / "ServiceApplicationSmokeTest.java").write_text("package example; class ServiceApplicationSmokeTest {}")
                self.assertEqual(["example.ServiceApplicationSmokeTest"], expected_classes("sample", "application-smoke"))

    def test_report_without_executed_cases_cannot_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "TEST-example.MySqlAcceptanceTest.xml"
            report.write_text('<testsuite name="example.MySqlAcceptanceTest" tests="2" failures="0" errors="0" skipped="0"/>')
            self.assertFalse(summarize_reports(Path(directory))["passed"])

    def test_skipped_mysql_tests_cannot_count_as_acceptance(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "TEST-example.MySqlAcceptanceTest.xml"
            report.write_text('<testsuite name="example.MySqlAcceptanceTest" tests="2" failures="0" errors="0" skipped="2"><testcase name="one"><skipped/></testcase><testcase name="two"><skipped/></testcase></testsuite>')
            result = summarize_reports(Path(directory))
            self.assertFalse(result["passed"])
            self.assertEqual(2, result["skipped"])


if __name__ == "__main__":
    unittest.main()
