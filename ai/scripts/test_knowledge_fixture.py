"""跨服务验收必须拒绝损坏或指向现有远端服务的就绪文件。"""
import json
import tempfile
import unittest
from pathlib import Path
from knowledge_http_fixture import read_fixture


class KnowledgeFixtureTest(unittest.TestCase):
    def test_remote_endpoint_cannot_be_used_as_isolated_fixture(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fixture.json"
            path.write_text(json.dumps({"schemaVersion": 1, "baseUrl": "http://example.com:8103",
                                        "controlUrl": "http://127.0.0.1:9999/control"}))
            with self.assertRaisesRegex(RuntimeError, "本机"):
                read_fixture(path)


if __name__ == "__main__":
    unittest.main()
