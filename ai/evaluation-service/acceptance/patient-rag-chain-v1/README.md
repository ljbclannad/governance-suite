# 患者 RAG 完整链路验收

本包通过真实 `POST /api/chat` 与 `/api/chat/stream`，运行 Java 意图路由、知识库 HTTP、真实 RAGFlow 检索、真实 DashScope `qwen-plus` 生成、引用校验与 MySQL 问答持久化。复用 [knowledge-v1](../knowledge-v1/README.md) 中成人记录卡、当前流程两份合成原文及哈希，不改现有 PoC 资料。结果见 [验收记录](验收记录.md)。

全新系统、单实例；每次从当前初始化 SQL 创建隔离 MySQL，通过 Java API 新建独立 RAGFlow dataset，再上传、解析、核对正文、审核发布。实验模型覆盖只作用于测试进程，业务默认模型配置不变。

## 固定场景与判定

[dataset.json](dataset.json) 冻结 `patient-rag-real-chain/v1` 的 8 个场景：

| 场景 | 判定 |
| --- | --- |
| 未审核资料 | 患者调用知识库；本地发布过滤短路，不调用 RAGFlow 或生成；无引用拒答 |
| 已审核的首轮知识问答 | 实际检索与生成，回答日期、时间、来源，附可追溯来源 |
| “那缺少来源时怎么标记” | 同会话带背景重新检索，回答“待补充” |
| 记录项与当前颜色 | 一轮合并两份真实检索证据，各自引用 |
| 继续问颜色 | 理解最近的颜色话题，绿色替代蓝色 |
| 每周减重数值 | 即使有相似检索结果，模型也必须判断证据不支持，拒答无引用 |
| 历史有答案、本轮撤回审核 | 同一会话重新检索后拒答，不沿用历史答案或引用 |
| SSE 双来源问答 | 证据事件、完整已校验回答及 DONE，保存的正文与响应一致 |

确定性评分要求知识库/远端调用路径正确、没有普通模型生成、必需来源齐全、原文与版本一致、引用属于本轮检索、问答按同一会话持久化。语义忠实性仍逐项对照原文审核；所有 HUMAN_REVIEW 门禁保留 PENDING，不把代理审阅自动作为真人签收。

## 运行与隔离

从 `governance-suite` 根目录执行，需要本机 Java 17、Maven、Python 3、`mysqld/mysql/mysqladmin`，以及可用的已授权 RAGFlow 本机转发端口。入口使用 `http://127.0.0.1:9390`，只读连接既有远端服务。

```bash
EVALUATION_PORT=18104 EVALUATION_DATA_DIR=/绝对路径/独立评测目录 \
  mvn -f ai/evaluation-service/pom.xml spring-boot:run

# 需已注入 DASHSCOPE_API_KEY、RAGFLOW_API_KEY；不会输出密钥。
python3 ai/evaluation-service/run_patient_rag_chain.py \
  --evaluation-url http://127.0.0.1:18104 \
  --output-dir /绝对路径/新建录制目录 --interactive
```

`RAGFLOW_API_KEY` 未在环境中设置时，仅解析本机 `~/.zshrc` 中唯一的同名单行字面赋值，不加载整个配置。Embedding、rerank 完整 ID 与 GeneralChunker 解析配置采用本次已验证部署的实验值，见启动脚本；换部署时必须先核验，不能把这些 ID 当通用默认值。

交互输入 `rerun` 在同一隔离库重编译并重启聊天测试进程，再执行相同场景；输入 `stop` 正常关闭本次本地进程，保留远端隔离资源供核对，不执行删除。每次新运行都会创建远端测试资源，不应作为无成本的日常单元测试。

透明代理只允许向本轮新建的 dataset 上传、解析和检索；禁止更新已有 dataset 配置及 DELETE。记录请求/响应正文，不保存 Authorization 或服务身份请求头。原始材料只有合成资料，不接入患者信息。

## 产物与边界

每轮立即保存各题响应、检索与模型请求/响应、来源映射、MySQL 历史、耗时；汇总为 `run.json`，提交到现有 evaluation-service，保存正式报告、工程汇总与待审清单。`resources.json` 保留远端 ID 与本地修订/片段映射。初次排障记录不覆盖。

本地运行目录还包含构建日志、临时数据库路径。MySQL 私有目录中的 `private-test-env.json` 含临时账户凭据，不可归档或提交。

- Redis/Elasticsearch 使用隔离边界替身；保留真实 Redis 模板和业务服务，Redis 替身支持本轮上下文读写，但不模拟 TTL 到期、真实网络、脚本和重启恢复。
- 访客入口避免调用画像、长期记忆和医生服务；这不是这些业务的验收。
- 代理缓冲上游响应后转发，保留 SSE 协议内容；耗时不用于首 Token、流式延迟或容量结论。
- 两份合成短资料验证工程闭环，不代表真实医学资料的解析、召回、忠实性普遍达标；正式医学知识仍需专业审核。
- 模型或远端故障原样记录；不切换模型、不伪造成功、不改题目使失败消失。计费 Token 未收集齐时保持未知。

初次采集曾有 mysql batch 二次转义与 SSE 会话字段缺失，修正后的入口使用 HEX 读取原文并绑定会话。对于已录制结果，可在该次隔离 MySQL 尚运行时追加核验报告，不覆盖原始报告：

```bash
python3 ai/evaluation-service/audit_patient_rag_chain.py \
  --source /绝对路径/录制目录/run-3 \
  --output /绝对路径/录制目录/run-3-verified
```

该命令只重新读取本轮 MySQL，并核验原始检索片段和来源；不重新调用模型，不更改原始回答与门禁。审核时以追加报告对应的 `review-pending.json` 为准。

离线回归：

```bash
mvn -f ai/ai-chat-service/pom.xml \
  -Dtest=TaskTriggerRouterTest,SessionContextServiceTest,ChatRealChainBoundaryTest,MedicalKnowledgeQaServiceTest,KnowledgeAnswerGeneratorTest,ChatTurnPolicyTest,AiChatServiceConcurrencyTest,AiChatStreamServiceTest test
python3 -m unittest discover -s ai/evaluation-service -p 'test_*.py'
```
