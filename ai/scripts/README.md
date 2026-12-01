# 数据库维护与 Java 核心验收工具

本目录的 Python 文件用于开发期生成、检查和自动验收，不属于业务服务运行时。部署数据库使用 AI 根目录的 `init-databases.sql`，无需在服务器安装或执行这些 Python 工具。

按用户 2026-12-01 的清理要求，仅保留下面 10 个长期工具及测试；本次真实 RAGFlow PoC 的导入、校订、检索评测、报告复算和配套 Python 测试已删除。历史报告、题集、片段快照和观测继续保留，远端知识库未随脚本清理而删除。

| 用途 | 保留文件 |
| --- | --- |
| 生成初始化 SQL、检查结构及实体映射 | [generate_init.py](generate_init.py)、[check_schema.py](check_schema.py) |
| 创建隔离 MySQL、验证初始化结构 | [mysql_sandbox.py](mysql_sandbox.py)、[verify_mysql.py](verify_mysql.py) |
| 编排 Java 持久化、启动、HTTP 和进程恢复验收 | [run_java_acceptance.py](run_java_acceptance.py) |
| 验收用知识库 HTTP 替身与进程恢复场景 | [knowledge_http_fixture.py](knowledge_http_fixture.py)、[knowledge_process_recovery.py](knowledge_process_recovery.py) |
| 验收编排、就绪文件和报告判定的回归测试 | [test_acceptance_reports.py](test_acceptance_reports.py)、[test_knowledge_fixture.py](test_knowledge_fixture.py)、[test_process_recovery.py](test_process_recovery.py) |

从 `governance-suite` 执行最小离线检查：

```bash
python3 ai/scripts/generate_init.py --check
python3 ai/scripts/check_schema.py
PYTHONPATH=ai/scripts python3 -m unittest test_acceptance_reports test_knowledge_fixture test_process_recovery -v
```

需要真实本机 MySQL 的 Java 核心验收入口保留如下，依赖、影响范围及具体参数见[数据库说明](../数据库初始化说明.md)和[测试分层](../人工智能服务测试分层.md)：

```bash
python3 ai/scripts/verify_mysql.py
python3 ai/scripts/run_java_acceptance.py --module knowledge-base-service
python3 ai/scripts/run_java_acceptance.py --suite application-smoke
python3 ai/scripts/run_java_acceptance.py --suite knowledge-http
python3 ai/scripts/run_java_acceptance.py --suite knowledge-recovery
```

核心验收使用独立数据和 RAGFlow 替身，不代表真实 RAGFlow 解析或模型效果通过。已删除 PoC 工具的历史命令不能继续执行；删除工具也不改变历史测量结果或已发现的质量缺口。后续单次运维不再为每次操作向本目录增加一套专用入口。
