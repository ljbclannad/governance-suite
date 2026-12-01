"""恢复报告不能把正常关闭或重复远端写入当作强停恢复通过。"""
import unittest
from knowledge_process_recovery import assert_crash_proof, assert_remote_unique


class ProcessRecoveryProofTest(unittest.TestCase):
    def test_graceful_exit_cannot_count_as_forced_process_stop(self):
        with self.assertRaisesRegex(RuntimeError, "SIGKILL"):
            assert_crash_proof(101, 102, 0)
        with self.assertRaisesRegex(RuntimeError, "新的 Java 进程"):
            assert_crash_proof(101, 101, -9)
        assert_crash_proof(101, 102, -9)

    def test_repeated_upload_is_rejected_even_when_remote_count_is_one(self):
        with self.assertRaisesRegex(RuntimeError, "重复"):
            assert_remote_unique({"datasetCount": 1, "documentCount": 1, "createCalls": 1,
                                  "uploadCalls": 2, "parseCalls": 1})


if __name__ == "__main__":
    unittest.main()
