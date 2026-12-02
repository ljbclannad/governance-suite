# 医疗知识库服务

知识库 Java 主链路使用 RAGFlow 作为唯一检索后端。整个 AI 系统按[全新建设约束](../AGENTS.md#建设前提整个-ai-系统全新建设)实施，不承接旧业务数据、旧索引或旧异步任务，不提供 native 后端选择、双写或跨后端回退。患者长期记忆仍由独立的 `vector-memory-service` 管理。

当前实现覆盖建库任务、原件保存、异步上传解析、片段快照、审核发布、检索和远端清理。Java 契约、状态流转及隔离 MySQL 持久化已有自动验收；真实部署接口契约见[验收记录](../ragflow/RAGFlow真实接口契约验收记录.md)。[单指南失败基线](../ragflow/RAGFlow解析与检索质量验收记录.md)及[隔离候选校订](../ragflow/RAGFlow隔离候选修复对照记录.md)完成已知失败集修复，单文档 Recall@5 从75%升至100%。后续[五资料泛化验收](../ragflow/RAGFlow多资料泛化验收记录.md)已导入其余4份资料、完成348次真实检索，但新单文档题 Recall@5 为60%，跨文档重排组为33.33%，旧题重排组也降至95.83%，泛化预检未通过。该质量实验期间原 PoC 保持不变；后续按用户明确要求补齐“成人体重管理知识库”，现为 5 份文档、353 个片段，详见[入库记录](../ragflow/成人体重管理知识库入库记录.md)。入库冒烟通过不代表质量验收通过。固定输入和历史观测见[泛化包](acceptance/ragflow-generalization-v1/README.md)；解析／检索改善、医学复核、回答链路与负载延迟仍待收尾，见[实施方案](../ragflow/RAGFlow接入实施方案.md)。

## 配置与初始化

所有命令从 `governance-suite` 根目录执行。

| 配置 | 用途 |
| --- | --- |
| `KB_SERVICE_TOKEN` | 调用知识库业务接口的服务身份凭据；知识库、患者服务和医生服务配置同一值，与 RAGFlow 凭据独立 |
| `RAGFLOW_BASE_URL` | RAGFlow 服务根地址，不含 `/api/v1`；默认 `http://localhost:9380`，需按实际部署修改 |
| `RAGFLOW_API_KEY` | RAGFlow API 凭据，仅环境变量注入 |
| `RAGFLOW_EMBEDDING_MODEL` | 新 dataset 使用的完整 Embedding 模型标识，必须匹配实际 RAGFlow 配置 |
| `RAGFLOW_RERANK_MODEL` | 检索请求使用的完整重排模型标识；`rerank=true` 而未配置时明确报告不可用 |
| `RAGFLOW_PARSER_CONFIG_JSON` | 组件式解析配置的 JSON 对象，默认 `{}`；保留组件键、数字、布尔与数组类型 |
| `KB_STORAGE_PATH` | 原件与抓取产物的持久化目录；默认 `data/kb`，服务器应挂载持久化目录 |
| `RAGFLOW_WORKER_ENABLED` | 是否处理持久化同步任务，默认 `true`；设为 `false` 可暂停后台处理 |

`knowledge-base.ragflow.parser-config-json`（环境变量 `RAGFLOW_PARSER_CONFIG_JSON`）使用 RAGFlow 1.0 的组件式 JSON 字符串；默认空对象采用远端默认解析配置。例如 `{"GeneralChunker:SixApplesFall":{"chunk_token_size":128,"delimiters":["\n"]}}`。不通过嵌套 Spring Map 配置组件，避免冒号、下划线和数组被改写。无效 JSON 或非对象在远端建库前报告 `INVALID_PARSER_CONFIGURATION`，修复配置后普通 retry 即可。PoC 时需明确核验语言、PDF 解析器、切片与表格效果。模型与解析配置在正式建库前锁定，已有 dataset 不会因为修改环境变量而自动重解析。

全部 `/api/kb` 及其子路径要求请求头 `X-KB-Service-Token: <KB_SERVICE_TOKEN>`，包括建库、文档治理与检索；缺失或错误凭据返回 HTTP 401／`SERVICE_UNAUTHORIZED`，知识库未配置凭据返回 HTTP 503／`SERVICE_AUTH_NOT_CONFIGURED`。新系统不开放匿名兼容入口。`/actuator` 健康探针不使用业务凭据，监控访问范围由部署环境控制。服务凭据只通过环境变量注入，不能写入源码、日志或测试报告；该凭据用于服务身份校验，尚未区分管理操作与只读检索角色。

完整表结构见 [init_kb_service.sql](src/main/resources/db/init_kb_service.sql)，已同步到 AI 总初始化脚本的知识库部分。六张知识库表以模块脚本为维护源，总入口保留相同定义，并由 `RagflowSchemaTest` 防止漂移。二选一初始化方式：

- 全新 AI 环境：按[数据库说明](../数据库初始化说明.md)执行总初始化步骤，知识库表已包含新字段。
- 仅初始化知识库：预先创建 `governance` 数据库后执行下述模块脚本。

```bash
mysql -h127.0.0.1 -P3306 -uroot -p governance < ai/knowledge-base-service/src/main/resources/db/init_kb_service.sql
mvn -q -pl ai/knowledge-base-service spring-boot:run
```

脚本只用于全新结构初始化。知识库表使用普通 `CREATE TABLE`，目标表已存在时直接报错，避免 `IF NOT EXISTS` 掩盖结构不匹配；不提供 `ALTER`、历史回填或删库步骤。已清理 Milvus、本地切片参数、旧去重字段及片段独立发布状态，增加文档内容、远端身份和修订内片段唯一约束。运行服务不自动执行 SQL。知识库启动和主链路不再创建 Milvus、DashScope Embedding 客户端；未删除的本地解析／向量实验源码不构成备用后端。

## 首次建库和导入

```bash
curl -X POST http://localhost:8103/api/kb \
  -H "X-KB-Service-Token: $KB_SERVICE_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"requestKey":"adult-weight-management-test-001","name":"成人体重管理测试库","description":"仅用于隔离测试","createdBy":"operator"}'
```

`requestKey` 必填，重复请求复用原 `kbId` 和建库任务；同键不同名称／描述被拒绝。响应表示本地已登记，`GET /api/kb/{kbId}` 的 `syncStatus=READY` 才表示 dataset 绑定就绪。建库请求不接受旧的本地切片参数；解析设置在 RAGFlow 配置中管理。

```bash
curl -X POST 'http://localhost:8103/api/kb/<kbId>/documents' \
  -H "X-KB-Service-Token: $KB_SERVICE_TOKEN" \
  -F 'file=@/替换为实际目录/合成测试资料.pdf' \
  -F 'title=合成测试资料' \
  -F 'tags=doc_type:指南,source_type:guideline,population:成人' \
  -F 'businessDomain=medical' -F 'source=synthetic' \
  -F 'applicableScope=patient_education,doctor_assistant' -F 'trustLevel=HIGH'
```

只接受 PDF、Markdown 和文本，默认上限 20 MB。原件保存后在一个数据库事务内登记文档和 INGEST 任务。相同知识库、相同文件内容使用同一本地身份；重复上传不重复发布，元数据不一致时拒绝覆盖。删除的文档不能通过重复上传复活。

文档从 `reviewStatus=pending` 开始，上传提交的审核标签不能使其自动发布。文件名与持久化路径分离，使用独立文件名避免并发覆盖。登记失败或并发重复上传可能留下未引用原件，目前保留供核对，不自动删除；原件清理需单独授权。

后台处理顺序：核对远端文档 → 上传 → 启动解析 → 查询状态 → 分页读取全部片段 → 核对数量与文档身份 → 原子保存快照。实际部署返回 `ingestion_status`：`UNSTART` 可提交解析，`CREATED/SCHEDULED/RUNNING/STOPPING` 继续轮询且不重复提交，`COMPLETED` 同步片段，`FAILED/STOPPED` 转人工处理；缺失或未知值拒绝继续，不使用文档示例中的 `run` 字段。`indexRevision=revision` 且片段非空表示本次索引已就绪。只有审核通过、未归档、未失效的就绪文档才会发布。

```bash
curl -X POST 'http://localhost:8103/api/kb/<kbId>/documents/<docId>/governance/review' \
  -H "X-KB-Service-Token: $KB_SERVICE_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"expectedRevision":1,"reviewStatus":"approved","reviewer":"test-reviewer","reviewComment":"已核对合成原文与片段"}'
```

审核和失效请求必须携带 `expectedRevision`，值来自操作者本次查看的文档详情 `revision`；发生重处理后必须重新查看，缺失或过期修订返回 `INVALID_STATE`。审核状态仅允许 `pending`、`approved`、`rejected`，审核人必填。审核可先于解析完成，但不能绕过索引就绪条件；审核与失效事件在 `knowledge_governance_event` 中与状态变更一同提交。元数据由上传和审核显式提供，本链路不再自动调用 DeepSeek 提取元数据或做语义去重。

## 状态、重试与治理

- `GET /api/kb/{kbId}/documents/{docId}`：处理阶段、审核状态、当前修订、索引修订及错误类别。
- `GET /api/kb/{kbId}/documents/{docId}/chunks`：当前处理修订的片段快照；管理员查看片段不代表其已获发布许可。
- `GET /api/kb/{kbId}/documents/{docId}/parse-result`：当前修订的本地解析完成记录（含 `indexRevision`），不返回模型摘要、自动关键词或语义去重字段。
- `GET /api/kb/{kbId}/sync-jobs`：持久化任务、阶段、重试次数和错误码。
- `POST /api/kb/{kbId}/sync-jobs/{jobId}/retry`：重新核对并执行 `ATTENTION` 任务，默认不重复提交结果不确定的写操作。

建库／上传前先持久化 `CREATE_SENT`／`UPLOAD_SENT`。发生超时或进程重启后，按确定的远端名称核对已创建对象；找到则继续，找不到且不能确定远端未执行时转 `ATTENTION`。此时只有操作者核验远端确实未执行后，才可使用 `?confirmRemoteAbsent=true` 重置提交阶段。解析提交也使用相同的结果不确定处理原则。缺少 Embedding 配置或本地原件不可读会在远端写入前明确失败，修复配置／原件后普通重试即可，不要求确认远端未执行。普通检索没有自动重试；后台可重试故障默认最多 3 次，随后转人工处理。

- 归档、失效、删除：本地先不可见。文档和知识库删除登记远端清理任务，保留本地身份、映射与原件；远端失败不会恢复可见性。重复删除文档复用同一清理任务；知识库删除会等待结果不确定的建库任务完成核对，再清理 dataset 并结束其剩余任务。
- 激活：要求已审核、索引就绪且未失效；审核通过不能撤销失效决定。
- 重处理：当前任务已完成，或处于 `ATTENTION` 且远端文档 ID 明确时，允许创建新处理修订并重新等待审核；重处理期间文档不可检索，不提供历史索引回退。运行中或上传结果不确定的任务须先通过同步任务接口核对。
- 已撤销目标的异步结果：不能覆盖当前治理状态；已创建的远端对象进入清理流程。

这里的重启恢复仅针对新系统自身运行中产生的任务，不是旧系统任务迁移。

解析期限由 `knowledge-base.ragflow.parse-timeout` 配置，默认 2 小时，从当前 INGEST 任务的 `createdAt` 起计，排队与应用停机时间均计入。超过期限会报告 `PARSE_DEADLINE_EXCEEDED` 并进入 `ATTENTION`，不能据此宣称任意停机时长后都能自动恢复。操作者核对原件、远端状态与配置后，可通过公开普通 retry 接口重新核对；当前实现会重置任务创建时间和本轮解析预算。

网页抓取和本地清单导入仍使用 `/documents/crawl`、`/documents/local-batch-import` 入口，最终调用同一异步上传流程。抓取成功或清单导入成功表示已接收，后续需查询解析与审核状态。

`POST /api/kb/{kbId}/documents/{docId}/reprocess` 会结束可替换的失败任务，并排队清理对应远端文档；新修订必须重新审核，旧审核标签、处理完成时间和错误阶段会清空。

## 检索契约

```bash
curl -X POST 'http://localhost:8103/api/kb/<kbId>/search' \
  -H "X-KB-Service-Token: $KB_SERVICE_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"query":"合成测试问题","topK":5,"rerank":true,"hybridSearch":true,"useRewrite":true,"retrievalProfile":"patient_education"}'
```

术语归一后，`useRewrite=true` 通过本地医疗规则扩写查询，不调用额外生成模型；RAGFlow 执行召回和可选的一次相关性重排，本地只做医疗规则排序。

`hybridSearch=false` 表示远端关键词相似度权重设为 0；`true` 默认使用关键词权重 0.7。`similarityThreshold` 未传时使用 `knowledge-base.ragflow.similarity-threshold`（初始候选值 0.2，待 PoC 校准）。向量候选 `knn-top-k=1024`、近邻候选 `knn-num-candidates=2048`、远端返回／重排候选 `candidate-count=50` 与业务 `topK`（1～20）分别配置。

查询前筛出本地允许检索的远端文档 ID，空白名单直接返回，不把空数组传给远端扩大成全库检索；HTTP 返回后再次检查当前文档状态，并校验 dataset、文档、片段修订和正文快照。远端界面改动的正文在重新同步、审核前不能成为业务证据。知识编译结果和 GraphRAG 默认关闭。

过滤语义：同一标签字段多值为 OR，不同字段为 AND；普通标签逐项匹配。`trustLevel` 是最低可信级别，`applicableScope` 可在文档中用逗号声明多个用途。明确给出的 `documentTypes` 不被场景默认值扩宽；患者场景默认允许患教材料、指南和共识，仍需文档声明患者适用范围。到期或过期日期格式无效的文档不检索。`publishDateFrom` 非法日期直接返回 HTTP 400，不伪装成无结果。无匹配结果不自动换后端。

| `retrievalStatus` | 含义 | `success` |
| --- | --- | --- |
| `HIT` | 有通过校验的证据 | true |
| `EMPTY` | 检索或过滤后无结果 | true |
| `NO_PUBLISHED_EVIDENCE` | 没有已发布且有效的文档 | true |
| `NOT_READY` | dataset 绑定未就绪 | false |
| `NOT_FOUND` | 知识库不存在或已删除 | false |
| `UNAVAILABLE` | 远端故障、配置缺失或本地校验不可用 | false |

外层 `ApiResponse` 表示业务入口成功处理了请求；调用方必须同时检查内层 `success` 和 `retrievalStatus`。返回 `backend=ragflow`、安全的 `degradedReason` 以及本地 `docId`／`chunkId`；`metadata` 包含索引修订、原文位置、远端原始评分和分数类型。位置以远端原始 JSON 表达，缺失时为 null。最终 `score` 包含本地规则调整，不是正确率。

最终证据正文默认总计不超过 6000 字符。超过剩余预算的片段整段跳过，继续尝试其余候选，绝不从中间截断表格、单位、条件或例外；全部无法装入时返回 `EMPTY`，`degradedReason=EVIDENCE_EXCEEDS_CONTEXT_BUDGET`。调用方仍须计入自己的上下文 Token 预算。`diversifyDocuments=true` 时优先保留不同本地文档的完整候选，再按原排序补齐；默认 false，不增加远端调用，也不能补回未进入候选集的证据。过滤后不足 TopK 时返回现有可靠结果，不无限补召回。

## 超时、日志与测试

远端检索默认单次 2 秒；离线 HTTP／一次分页遍历预算 30 秒，解析等待预算 2 小时。医生 HTTP 总时限 2.5 秒，知识工具 3 秒且单次执行；禁止工具层和客户端叠加重试。数据库与完整请求耗时仍需真实环境实测，这些配置不等于已验证的端到端 SLA。

指标：`kb.ragflow.search.total`、`kb.ragflow.search.duration`、`kb.ragflow.filtered.total`、`kb.ragflow.context.skipped{reason=whole_chunk_budget}`。检索审计只记录查询长度、证据身份和来源，不写完整患者查询或回答。同步任务本身保留失败阶段、错误分类和执行次数。

```bash
mvn -f ai/knowledge-base-service/pom.xml test
mvn -f ai/ai-chat-service/pom.xml -Dtest=MedicalKnowledgeQaServiceTest,KnowledgeBaseQaClientTest test
mvn -f ai/doctor-assistant-agent/pom.xml -Dtest=HealthKnowledgeServiceTest,KnowledgeBaseClientTest,PatientTaskKnowledgeEvidenceFlowTest,ToolRegistryTest,DoctorToolDefinitionRegistryTest test
```

H2 测试覆盖事务、去重、审核／解析分离、撤销、任务重启核对；本地 HTTP 替身覆盖 RAGFlow 错误码、分页和超时。当前 API 实现依据：[RAGFlow 1.0 HTTP 文档](https://ragflow.io/docs/v1.0.0/http_api_reference)。

`KnowledgeBaseApplicationSmokeTest` 使用真实主应用启动随机 HTTP 端口，在全新 MySQL 上验证配置绑定、`/actuator/health` 的数据库状态、正常关闭后的连接池与端口释放及追踪线程退出。保留完整业务装配，关闭 Nacos、后台同步和 Redis 健康探测；RAGFlow 地址指向本地 HTTP 替身，原件目录使用新临时目录。运行 `python3 ai/scripts/run_java_acceptance.py --suite application-smoke --module knowledge-base-service` 可自动准备和关闭环境。该层不执行跨服务业务链路或真实 RAGFlow 调用，详见[启动冒烟说明](../人工智能服务测试分层.md#完整应用启动冒烟)。

`RagflowMySqlAcceptanceTest` 补充全新 MySQL 的闭环验收。测试由 MockMvc 调用公开 Controller，使用真实 Spring Service、MyBatis/JDBC 和事务，RAGFlow 由有状态的本地 HTTP 替身提供；不 Mock 内部持久化组件。覆盖建库／上传幂等、解析和审核分离、发布检索、归档／激活／撤销／删除、无效治理日期的事务回滚、重处理后的过期审核拒绝、上传响应超时恢复及检索超时恢复。

推荐从 `governance-suite` 根目录运行 `python3 ai/scripts/run_java_acceptance.py --module knowledge-base-service`，自动创建隔离数据库并检查实际执行结果；完整说明见[测试分层](../人工智能服务测试分层.md#全新-mysql-与-java-持久化验收)。

验收只允许 `127.0.0.1` 上的隔离 MySQL，必须先按[数据库初始化说明](../数据库初始化说明.md)执行当前全新环境脚本。测试自身不建表、不清库、不直接改任务状态；使用唯一业务身份及临时合成原件。只有显式设置 `AI_TEST_MYSQL_ENABLED=true` 才运行，普通 `mvn test` 跳过。由统一验收入口提供下列环境变量后，从 `governance-suite` 根目录执行：

```bash
# AI_TEST_MYSQL_URL=jdbc:mysql://127.0.0.1:<临时端口>/governance?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true
# 同时提供 AI_TEST_MYSQL_USERNAME、AI_TEST_MYSQL_PASSWORD、AI_TEST_MYSQL_ENABLED=true
TZ=UTC mvn -f ai/knowledge-base-service/pom.xml -Duser.timezone=UTC -Dtest=RagflowMySqlAcceptanceTest test
```

验收关闭 Nacos 和自动同步轮询，手动运行 worker；超时恢复会重新创建 worker、store 和 HTTP client，从真实 MySQL 中继续本次运行产生的任务，不涉及旧任务迁移。该用例验证后台运行时重建后的持久化恢复，未执行 JVM 强杀或整机断电；真实 Java 进程强停由下述独立验收覆盖。临时原件和审计文件保留在系统临时目录供排查，不自动删除。该 MySQL 替身用例不验证实际 RAGFlow API／模型；真实接口结果见[契约验收记录](../ragflow/RAGFlow真实接口契约验收记录.md)，解析质量、检索效果、整机故障恢复及完整业务端到端仍需单独验收。

跨服务 HTTP 验收使用测试源码中的 `KnowledgeBaseHttpFixtureMain` 启动真实 `KnowledgeBaseServiceApplication`、隔离 MySQL 与本地 RAGFlow 替身。它通过真实 HTTP 建库、上传合成材料，并手动推进解析，分别为患者和医生准备独立的 `READY/pending` 文档；审核、检索与撤销仍由消费者测试调用业务 API。生产应用没有测试控制接口。

推荐从 `governance-suite` 根目录执行统一入口，它会准备隔离 MySQL、构建测试依赖、启动和关闭知识库 Java 子进程，并顺序运行患者与医生验收，无需手写 classpath：

```bash
python3 ai/scripts/run_java_acceptance.py --suite knowledge-http
# 只验收单个调用方时追加 --module ai-chat-service 或 --module doctor-assistant-agent
```

手动排障时，先提供上述隔离 MySQL 环境及 `AI_TEST_KB_FIXTURE_READY_FILE`（不存在的私有就绪文件路径），再从同一工作目录执行：

```bash
mvn -f ai/knowledge-base-service/pom.xml test-compile dependency:build-classpath \
  -Dmdep.includeScope=test -Dmdep.outputFile=/tmp/kb-http-fixture.classpath
TZ=UTC java -Duser.timezone=UTC \
  -cp "ai/knowledge-base-service/target/test-classes:ai/knowledge-base-service/target/classes:$(cat /tmp/kb-http-fixture.classpath)" \
  com.lx.governance.knowledgebase.ragflow.KnowledgeBaseHttpFixtureMain
```

fixture 只绑定 `127.0.0.1` 的随机端口。就绪 JSON 以 `0600` 权限原子写入，包含 `schemaVersion`、`baseUrl`、完整 `controlUrl`、合成 `serviceToken`／`controlToken` 和 `datasets.patient`／`datasets.doctor` 的 `kbId`、`docId`、`revision`、`title`、`content`；消费者通过 `AI_TEST_KB_FIXTURE_FILE` 指向它，不将内容输出到日志。控制地址仅允许携带 `X-Fixture-Control-Token` 的 POST，正文 `{"retrievalMode":"normal|timeout|unauthorized"}` 中选择一个模式，分别模拟正常响应、RAGFlow 检索超时或 RAGFlow 401。控制开关全局共享，两个消费者的验收顺序执行。标准输入发送 `stop` 或关闭输入可正常退出，SIGTERM 作为关闭兜底；临时合成原件保留，不自动删除。

这一层验证服务间真实 HTTP、知识发布边界与故障语义，RAGFlow 和生成模型仍使用合成替身，不代表 PoC 效果或实际模型验收通过。

## 真实 Java 进程强停恢复验收

从 `governance-suite` 根目录执行：

```bash
python3 ai/scripts/run_java_acceptance.py --suite knowledge-recovery
```

统一入口启动两个独立 Java 子进程：`RagflowCrashFixtureMain` 作为持续存活的远端 HTTP 替身，`KnowledgeBaseRecoveryProcessMain` 启动真实主应用和定时 worker（200ms 轮询、60s 同步 HTTP 超时）。入口仅向自己创建的知识库 Java PID 发送 `SIGKILL`，记录操作系统退出结果，再以相同 MySQL、原件目录及服务身份启动新进程；RAGFlow 替身在此期间保持存活。该入口不通过重新 new worker 模拟重启，不写 SQL 修正任务阶段，也不增加生产测试接口。

关卡均位于替身已接收写请求、返回 HTTP 响应前。入口检查以下场景：

| 强停位置 | 重启后要求 |
| --- | --- |
| 建库对象已创建，`CREATE_SENT` 尚未收到应答 | 按远端名称核对并自动绑定，同一知识库只创建一个 dataset |
| 原件已上传，`UPLOAD_SENT` 尚未收到应答 | 自动找到原件并继续解析，不重复上传 |
| 解析已完成，`PARSE_SENT` 尚未收到应答 | 自动核对解析结果并保存当前修订快照，不重复提交解析 |
| 原件已上传，但重启后远端列表暂时不可见 | 停在 `ATTENTION`，不猜测远端未执行、不重复上传；恢复可见后经公开普通 retry 接口继续 |

前三个场景必须自动恢复，不能用人工 retry 掩盖恢复失败。第四个场景明确验证结果不确定时暂停、随后经人工处理恢复的边界；不使用 `confirmRemoteAbsent=true`。远端计数按本地 `kbId` 聚合同名 dataset，重复对象不会被覆盖后漏计。所有业务建库、上传、查询、审核与检索均通过公开 HTTP API。

两个测试 main 的就绪文件均以 `0600` 权限原子发布。RAGFlow 替身接收 `AI_TEST_RAGFLOW_CRASH_READY_FILE`，输出 `baseUrl`、完整 `controlUrl`／`statusUrl`、合成 API 凭据与随机控制凭据；控制请求要求 `X-Fixture-Control-Token`，支持单次 `arm`（`CREATE`／`UPLOAD`／`PARSE`）、`release` 与按知识库控制文档列表可见性。未释放关卡不能被覆盖。状态端返回关卡命中情况以及 dataset／文档数量和建库／上传／解析请求计数。

知识库进程接收 `AI_TEST_MYSQL_*`、`AI_TEST_RAGFLOW_CRASH_FILE`、`AI_TEST_KB_RECOVERY_STORAGE_PATH`、`AI_TEST_KB_RECOVERY_READY_FILE` 与跨重启不变的 `KB_SERVICE_TOKEN`；就绪文件仅包含本机地址、PID 和原件目录，不包含服务凭据。标准输入 `stop`／EOF 与 SIGTERM 用于正常收尾；故障场景的 SIGKILL 不执行关闭钩子。测试替身和 MySQL 均未被强停，因此这项验收不替代真实 RAGFlow、数据库宕机、整机断电或 PoC 效果验收。


## 真实 RAGFlow 接口契约验收

2026-12-01 已使用本机隔离 MySQL、独立 Java 应用、合成资料和真实 RAGFlow 完成契约验收，覆盖鉴权、HTTP／业务错误、上传解析、片段分页、审核发布及撤销；结果和保留资源见[验收记录](../ragflow/RAGFlow真实接口契约验收记录.md)。

此次真实 PoC 编排脚本及其 Python 测试现已按用户要求删除，报告与 Java 定向测试保留。数据库、启动、HTTP 链路及进程恢复的核心入口 `python3 ai/scripts/run_java_acceptance.py` 继续保留，范围和命令见[工具说明](../scripts/README.md)及[测试分层](../人工智能服务测试分层.md)。这些核心入口使用 RAGFlow 替身，不能替代新的真实环境联调。

## 来源元数据与校正版导入

上传 `POST /api/kb/{kbId}/documents` 在 multipart 中增加可选 `sourceMetadata` JSON 字符串。标题沿用 `title`，审核状态沿用本地治理字段；不要求兼容旧系统。示例（均为合成值）：

```json
{"publisher":"合成发布机构","version":"2025","publishDate":"2025-07","pageStart":4,"pageEnd":4,"section":"表1 分级标准","contentType":"表格","populations":["成人"],"originalFile":"original.pdf","originalSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}
```

- `publisher` 为发布机构；`version` 为原资料版本；`publishDate` 支持 `yyyy`、`yyyy-MM`、`yyyy-MM-dd`，只填写原始资料可证实的精度。
- `pageStart`、`pageEnd` 同时提供，采用原始 PDF 从 1 开始的物理页码，不能混用印刷页码、校正版页码或 RAGFlow 坐标；起始页不能大于结束页。`section` 记录原文章节或表图名称。整份 PDF 不应填成某个特定片段的页码。
- `contentType` 允许正文、表格、流程图、目录、参考文献、混合；`populations` 为人群数组，去除首尾空白、归一化现有别名后按输入顺序去重，例如 `" 成人 "`、`"adult"`、`"成年人"` 均归为 `"成人"`。内容类型按导入单元标记；混合 PDF 不会自动获得逐片段分类。`originalFile`、`originalSha256` 用于回查校正版对应的原件，平台不会据此推断内容正确。
- 未知字段、重复 JSON 键、尾随载荷、错误类型、无效日期、越界页码以及上传者自报 `reviewStatus` 会被拒绝。未提供的信息留空，不由模型补猜。整个 JSON 上限 8000 字符。
- 本地批量 manifest 的 `documents[].sourceMetadata` 使用 JSON 对象，经相同校验传入上传链路；仍需单独审核，不自动批准资料。
- 上传标签中的版本、发布日期、人群仅在对应结构化字段缺失时补入来源快照；显式 `sourceMetadata` 字段优先，并同步生成最终标签。只有完整日期生成 `publish_date` 标签；同一版本或日期存在多个不同标签且没有结构化字段覆盖时拒绝输入。
- 最终合并标签最多 512 个字符，与数据库字段长度一致。上传在保存原件、登记文档和任务前校验；治理操作增加审核标签后也校验，超限时整个事务回滚，不留下部分审核状态或事件。

内部以不可变的 `SourceMetadata` 保存来源事实，在输入、数据库和 HTTP 边界转换 JSON。规范化来源快照写入 `knowledge_document.source_metadata`，不会被后续治理覆盖。详情、列表、上传及治理响应中的 `sourceMetadata` 返回该快照的 JSON 字符串；新增 `currentSourceMetadata` 对象包含当前有效版本、发布日期、标题与审核状态，与检索引用使用相同的治理视图。

同步任务在解析前对已绑定的远端文档调用 `PATCH .../documents/{document_id}` 写入 `meta_fields`；失败沿用原任务重试，不创建第二份文档。远端字段是上传时的来源快照，不携带本地审核状态。治理接口后来更正的版本、发布日期，以本地返回值为准，不把远端快照当作当前发布权限。[接口依据](https://ragflow.io/docs/v1.0.0/http_api_reference)

检索请求支持 `publisher`、`section` 精确匹配，`contentTypes` 同字段 OR；与其他过滤字段 AND。既有 `populations`、`version`、`publishDateFrom` 继续使用本地标签过滤。只有完整发布日期参与 `publishDateFrom` 比较；仅有年或年月时不猜测具体日期，因此不会通过该日期下限筛选。空白名单不会向远端发起全库查询。

检索结果的 `metadata.sourceMetadata` 是对象，包含上述来源事实及服务端补充的 `title`、当前 `reviewStatus`。患者回答证据卡的 `sourceMetadata`、医生工具结果的 `metadata.sourceMetadata` 保留这些字段；患者生成提示词中的来源信息计入原有 Token 预算。元数据不替代正文证据，也不会使未审核、已撤销或修订不一致的文档变为可引用。

本次按全新环境修改 [模块初始化 SQL](src/main/resources/db/init_kb_service.sql) 并生成 [AI 总入口](../init-databases.sql)，无旧版本增量迁移脚本。隔离校正版、真实接口与检索结果见[解析修复及元数据验收](../ragflow/RAGFlow解析修复与元数据验收记录.md)。

### 本地批量导入的预检与失败隔离

`POST /api/kb/{kbId}/documents/local-batch-import` 的 `dryRun=true` 与实际导入使用同一条目绑定、文件类型及大小校验、元数据归一化和最终标签校验。预检返回规范化的 `tags`、`sourceMetadata`，不复制原件、不登记文档或同步任务，也不请求 RAGFlow。预检不验证知识库就绪状态、已有内容冲突或远端可用性；文件在预检后变更也可能影响实际导入结果。

完整清单必须是有效 JSON 对象且 `documents` 为数组；语法错误、重复键、尾随 JSON 或整体结构错误会在导入开始前拒绝整个请求。有效数组内逐条绑定和处理：单条字段类型、元数据、文件路径或导入错误只影响该条，后续条目继续。

每个结果包含从 1 开始的 `itemIndex`、来源路径以及可用的规范化元数据。失败结果的 `errorCode` 与 `errorMessage` 用于定位和修正对应条目：

| 情况 | `status` | `errorCode` |
| --- | --- | --- |
| 预检通过 | `DRY_RUN` | 无 |
| 实际接收成功 | 文档当前状态，通常为 `UPLOADED` | 无 |
| 文件不存在或不是普通文件 | `FILE_NOT_FOUND` | `FILE_NOT_FOUND` |
| 字段类型、元数据、文件类型或大小无效 | `FAILED` | `VALIDATION_FAILED` |
| 文件读取或登记异常 | `FAILED` | `IMPORT_FAILED` |

`importedDocuments` 仅统计实际接收成功的条目；`skippedDocuments = totalFiles - importedDocuments`，因此预检条目也计入 skipped。导入失败不回滚之前成功条目；修正后可重试，内容身份仍由现有上传去重逻辑核对。导入接收成功不等于解析或审核完成。

元数据模型与批量隔离优化沿用现有初始化表结构，不新增迁移脚本。离线回归从 `governance-suite` 根目录运行：

```bash
mvn -q -f ai/knowledge-base-service/pom.xml -Dtest=SourceMetadataTest,LocalDocumentBatchImportServiceTest,DocumentProcessingServiceTest,RagflowSearchServiceTest test
```
