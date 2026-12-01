# 减重管理医生助手 ReAct Agent

面向医生和健康管理团队的减重管理随访 Agent。当前项目聚焦：

- 体重进展分析
- 停滞期识别
- 饮食/运动依从性分析
- 结构化建议输出
- 高风险审批、证据链和降级治理

## 文档入口

- [产品导向说明](docs/减重管理医生助手产品概览.md)
- [工程导向说明](docs/减重管理医生助手工程指南.md)
- [流式链路架构说明](docs/医生助手智能体流式链路架构说明.md)

## 服务分层

- [`service.tool`](src/main/java/com/health/agent/service/tool) 提供具体工具调用的业务能力，包括患者资料查询、健康知识检索、体重停滞期识别、依从性分析和随访任务管理。例如，工具 `get_patient_profile` 通过 `PatientService.getProfile` 查询患者档案。
- [`service.agent`](src/main/java/com/health/agent/service/agent) 负责患者任务编排、会话与上下文管理、审批恢复和审计。从 `PatientTaskAgentService` 可以跟踪一次患者任务，从 `AgentSessionWorkflowService` 可以查看审批与恢复流程。

`calculate_bmi` 直接使用内置执行器计算 BMI，保留 `bmi`、`category`、状态更新和计算证据；不依赖已移除的 `McpBmiTool`、`BmiSkill` 扩展。提示词由场景模板或提示词注册表生成。

### 跟踪一次工具调用

以读取患者档案为例。开启下文的模拟模式后，第一轮模型回复会选择 `get_patient_profile`。调试时可以沿着这条路径设置断点。

| 步骤 | 看什么 | 源码入口 |
| --- | --- | --- |
| 1. 解析模型回复 | 完整 JSON 通过协议校验后，`finished=false` 分支将 `action.toolName`、`action.input` 和调用理由组装成 `ActionDecision`。流式入口也要等完整 JSON 到达。 | [ReActResponseParser.parse](src/main/java/com/health/agent/engine/ReActResponseParser.java) |
| 2. 取出动作 | 在引擎中定位 `thought.getAction()`。安全检查和重复动作检查通过后，引擎调用 `actionExecutor.execute(...)`。 | [ReActAgentEngine](src/main/java/com/health/agent/engine/ReActAgentEngine.java) |
| 3. 查找与执行 | 执行器按名称取出工具，检查权限、入参和风险等级。`get_patient_profile` 在启动时已由 `resolveExecutor` 绑定到 `getPatientProfile`；运行时由 `tool.getExecutor().execute(input)` 调用。 | [ActionExecutor](src/main/java/com/health/agent/engine/ActionExecutor.java) · [ToolRegistry](src/main/java/com/health/agent/tool/ToolRegistry.java) |
| 4. 查询与回写 | `PatientService.getProfile(customerId)` 查询档案。工具把业务数据、`patient_profile` 状态更新和来源证据放入 `ToolExecutionOutput`。执行器将其适配为 `PlatformToolOutput`，上下文服务再写入状态和证据。 | [PatientService](src/main/java/com/health/agent/service/tool/PatientService.java) · [输出适配器](src/main/java/com/health/agent/tool/PlatformToolOutputAdapter.java) · [上下文更新](src/main/java/com/health/agent/service/agent/AgentContextMutationService.java) |

改模型回复格式时看 `ReActResponseParserTest`，改工具绑定或业务返回值时看 `ToolRegistryTest`，改执行策略时看 `ActionExecutorTest`，改输出字段映射时看 `PlatformToolOutputAdapterTest`。从 `governance-suite` 根目录运行这四组测试：

```bash
mvn -pl ai/doctor-assistant-agent -am \
  -Dtest=ReActResponseParserTest,ToolRegistryTest,ActionExecutorTest,PlatformToolOutputAdapterTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

## 模型输入与调用成本

- 本版输入记为 `doctor-react-prompt-v2`，模型输出按 JSON 协议 `v1` 解析。运行快照记录实际使用的提示词版本。
- 患者任务首轮消息传任务标识与分析重点。患者原话、画像和记忆由每步的可见上下文统一提供。
- 模型只看到有执行器且通过当前用户、群组和租户访问检查的工具。角色首选工具从这个目录中选择。高风险工具的执行仍需审批。
- 发给模型的较早工具结果会把重复载荷改成同一结果内的引用。最新观察和独有事实原样保留，审批恢复与审计继续读取完整历史。
- 对比同一批任务时，可以用 `platform.tokens.prompt` 查看模型输入 Token，用 `agent.execution.steps` 和 `agent.execution.duration` 查看步数与执行耗时。

## 快速开始

### 环境要求

- Java 17+
- Maven 3.6+
- MySQL 8.0+
- Redis 7.0+

### 首次运行与验收

以下命令均从 `governance-suite` 根目录执行。示例使用本地 MySQL、Redis、Nacos 和模拟模型回复。工具查询、会话持久化和审计仍使用开发环境的真实依赖。

1. 按[数据库指南](../数据库初始化说明.md)准备独立的 `doctor_assistant` 开发库，在启动终端配置 `DOCTOR_DB_PASSWORD`，Redis 启用认证时配置 `REDIS_PASSWORD`。数据库默认账号为 `doctor_app`，可通过 `AI_DOCTOR_MYSQL_USERNAME` 覆盖。冒烟脚本使用合成患者 `C001` 和医生 `D001`。如需查看有数据的档案，[独立演示数据脚本](sql/schema-demo-data.sql)含该患者记录，默认不执行，仅用于人工选择的隔离空演示库。
2. 在终端一安装当前源码对应的共享依赖，并启动医生助手。将 `NACOS_NAMESPACE` 设为本地已有的开发命名空间 ID，默认值为 `ai-local`。模拟回复的开关是 `doctor.agent.runtime.use-mock`；需要验证真实模型时，注入 `DEEPSEEK_API_KEY` 并移除该启动参数。[运行配置](src/main/resources/application.yml)

   ```bash
   export AI_MIDDLEWARE_HOST=localhost
   mvn -pl ai/agent-platform-common -am -DskipTests install
   mvn -f ai/doctor-assistant-agent/pom.xml spring-boot:run \
     -Dspring-boot.run.arguments=--doctor.agent.runtime.use-mock=true
   ```

3. 在终端二确认健康端点返回 `UP`，再发送一次医生侧请求。脚本调用 `POST /api/agent/execute` 并打印 SSE 事件流。[冒烟脚本](test/agent-execute-smoke.sh)

   ```bash
   curl -fsS http://localhost:8088/actuator/health
   bash ai/doctor-assistant-agent/test/agent-execute-smoke.sh
   ```

   脚本退出码为 0 表示收到了 HTTP 200，响应中含有 `sessionId`，并出现了 `SUCCESS` 或 `PENDING_APPROVAL` 状态。要验证患者档案查询，可在同一会话的 `action` 事件中查找 `get_patient_profile`，再看随后的 `observation`；`PENDING_APPROVAL` 表示本轮已暂停等待医生复核。

完整环境变量与调试步骤见[运行指南](../本地运行与排障.md)。双角色操作见[随访演示](../高风险随访演示.md)。普通 ReAct 的提醒／报告工具仍是占位实现，详见[工具清单](../doctor-follow-up-analysis/references/工具清单.md#中风险工具)，与下述站内投递流程不同。

## 高风险随访提醒

普通聊天和 SSE 聊天共用现有的高风险关键词规则。试点开启时，命中的消息优先走随访复核，患者收到固定的安全指引。聊天服务仅在医生助手返回持久化任务编号后确认登记。匿名访客、责任医生缺失、限流、超时或灰度策略拦截时，患者会看到“当前无法确认随访复核已登记”。超时后可用相同请求编号查询同一轮结果。该场景不需要大模型，原文保存在医生复核记录中，收件箱只展示医生审核过的固定提醒。

### 患者任务的责任医生与查询契约

同步和流式分析入口均按服务端 `agent.follow-up-reminder.doctors` 的患者映射绑定责任医生，调用方可以省略 `doctorId`。普通任务缺少映射时返回 `SKIPPED`、`fallbackReason=DOCTOR_NOT_ASSIGNED` 和患者可见说明。上线普通 Agent 前也需配置该映射。两个分析接口仅供服务间调用，和进度接口共用 `FOLLOW_UP_SERVICE_TOKEN`。缺失或错误凭据返回 403，原始 Agent 事件仅供内部消费。

`GET /internal/patient-tasks/review-status` 接收 `customerId` 与 `conversationId`，使用与随访登记相同的 `X-Follow-Up-Token` 服务认证。返回值示例为 `{"status":"APPROVED","delivered":false}`。查询按最新审批任务编号排序，状态来自审批表，投递来自站内收件箱回执。普通复核获批可以没有投递。全新环境按[数据库初始化说明](../数据库初始化说明.md#新环境初始化)建表，不执行历史回填。

### 开启试点

1. 全新环境执行 AI 总初始化入口或本模块 [schema.sql](sql/schema.sql)，两者二选一；已包含随访、上下文、运行审计和归因结构，不再执行 migration 文件。
2. 为聊天和医生助手两个服务注入相同的 `FOLLOW_UP_SERVICE_TOKEN`，仅允许服务端通过受保护的网络访问 `/internal/patient-tasks/high-risk-follow-up`。聊天服务通过 `ai-chat.agent.service-id` 在 Nacos 定位医生助手实例，沿用 `ai-chat.agent.timeout-ms`。两服务使用同一 Nacos 命名空间和分组，服务间经过网络时使用 HTTPS。
3. 在医生助手配置中按患者 ID 分配责任医生。示例配置如下，替换为试点身份系统中的实际标识。

   ```yaml
   agent:
     follow-up-reminder:
       doctors:
         "[patient-demo]": doctor-demo
   ```

4. 将两侧 HTTP 入口接入已认证的 Servlet 身份。患者请求要求 `PATIENT` 角色，医生请求要求 `DOCTOR` 角色，`getUserPrincipal().getName()` 返回对应业务 ID。聊天请求中的 `customerId` 必须与登录患者一致。仅转发自定义身份请求头不能建立这个身份。仓库默认启动配置没有安装医疗身份提供方。
5. 在聊天服务设置 `HIGH_RISK_FOLLOW_UP_ENABLED=true`。试点复用现有 Agent 的任务类型、灰度与熔断策略，任务类型应放行 `RISK_STRATIFICATION_AND_ESCALATION`。该分支有独立开关，关闭后聊天恢复原有高风险路由；已创建的任务仍可处理。

### 从聊天到收件箱

| 操作 | 接口 | 约束与结果 |
| --- | --- | --- |
| 患者发起对话 | `POST /api/chat` 或 `POST /api/chat/stream` | 传 `customerId`、`groupId`、`requestId`、`message`，已有会话继续传 `conversationId`。每一轮分配独立的 `requestId`，网络重试沿用原编号和原文。 |
| 患者追问进度 | 在原聊天入口发送“刚才那条医生看了吗？” | 普通任务和高风险提醒均可查询，状态查询不调用模型。 |
| 医生查看依据 | `GET /api/agent/pending-tasks?doctorId=…`，或 `GET /api/agent/pending-tasks/{taskId}` | 工具名为 `high_risk_follow_up_reminder`。责任医生可见触发原文、会话 ID 和拟发送的提醒。 |
| 医生作出决定 | `POST /api/agent/pending-tasks/{taskId}/approve` 或 `/reject` | 请求体示例为 `{"reviewComment":"已核实本轮随访请求"}`。批准即完成站内投递；拒绝即结案。重复相同决定返回成功，反向决定返回 409。此场景无需调用 `/resume`。 |
| 患者读取提醒 | `GET /api/patient/follow-up-reminders`（医生助手服务） | 按登录患者返回最近 50 条已投递记录，字段为 `receiptId`、`message`、`deliveredAt`。翻页时将末条的 `receiptId` 作为 `beforeId`。 |

收件箱中的一条记录即站内投递回执，不能据此推断患者已阅读。工作台与患者端沿用同一个任务编号对账。聊天服务通过 `ai.agent.fallbacks` 的 `reason=high_risk_follow_up_unconfirmed` 统计无法确认登记的次数。

独立医生页 `/doctor.html` 使用 `GET /api/doctor/follow-up-tasks` 查询待办，使用 `GET /api/doctor/follow-up-tasks/{id}` 查询详情。提交到 `POST /api/doctor/follow-up-tasks/{id}/approve` 或 `/reject`，请求体为 `{"comment":"复核意见"}`。服务端从登录身份确认责任医生，拒绝待办时要求提供理由。

患者页面从聊天服务同源调用 `GET /api/patient/follow-up-progress?conversationId=…` 和 `GET /api/patient/follow-up-reminders`。聊天服务核对患者身份和会话归属后，使用服务间令牌查询医生服务的内部随访进度和收件箱。随访进度从该会话最近一条高风险随访读取，审批状态和投递标记分别返回。

### 验证

从 `governance-suite` 根目录运行以下命令，使用当前源码中的平台依赖构建两个模块。

```bash
mvn -pl ai/ai-chat-service,ai/doctor-assistant-agent -am \
  -Dtest=HighRiskFollowUpChatTest,HighRiskFollowUpIntegrationTest,AiChatServiceConcurrencyTest,AiChatStreamServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

集成测试默认用 H2 的 MySQL 模式，覆盖工作台审批、患者收件箱、并发创建和批准、拒绝与事务回滚。可用一个全新、隔离的 MySQL 测试库运行相同测试，传入 `-DfollowUpTest.jdbcUrl=jdbc:mysql://127.0.0.1:端口/测试库` 及 `-DfollowUpTest.user=测试用户`。测试会建表，使用合成身份与消息。测试账户密码可通过 `FOLLOW_UP_TEST_DB_PASSWORD` 注入。

## RAGFlow 医疗知识工具

知识工具统一访问 `knowledge-base-service`，不回退本地 `health_knowledge`，不缓存可被撤销的知识结果。`UNAVAILABLE`、`NOT_READY`、`NOT_FOUND` 或非法响应通过异常交给工具运行时报告失败；正常无证据返回空证据。客户端总时限默认 2500 ms、知识工具默认 3000 ms 且只尝试一次。`patientSafeReply`、结构化结果和人工复核职责保持不变。配置与状态见[知识库说明](../knowledge-base-service/README.md)。

医生服务与知识库需注入相同的 `KB_SERVICE_TOKEN`；医生侧绑定 `doctor.agent.knowledge-base.service-token`，通过 `X-KB-Service-Token` 请求头传递服务身份，不在日志中输出。知识库拒绝缺失或错误凭据，医生工具将此失败报告为证据不可用，不回退本地知识。

六个依赖知识库的工具（五个知识查询及 `generate_patient_education_points`）采用 `CONDITIONAL` 策略，每次调用重新核对发布状态，不使用工具运行时的跨调用结果重放；其他工具策略不变。未审核、撤销或正常空结果不生成 `HEALTH_KNOWLEDGE` 证据。患教工具无证据时仍可给出通用安全提示，但 `found=false`、证据来源与证据列表为空；这些提示不冒充检索所得知识。

知识查询及患教工具的证据条目保留 `metadata`，其中 `sourceMetadata` 包含发布机构、版本/日期、原文页码与章节、内容类型、人群及当前审核状态；字段来源于知识库响应，沿用工具输出预算与人工复核边界，不由医生模型补造。参见[来源元数据契约](../knowledge-base-service/README.md#来源元数据与校正版导入)。

## 全新环境 SQL

[schema.sql](sql/schema.sql) 是医生模块 13 张表的维护源，纯结构且不含演示数据；同步生成到 AI 总初始化入口。处方表与当前 `PrescriptionRecord` 字段对齐。完整执行顺序、验证及演示资料边界见[数据库指南](../数据库初始化说明.md)。

### Java 持久化验收

从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --module doctor-assistant-agent
```

统一入口创建隔离 MySQL、执行当前全新环境初始化，再运行 `DoctorPersistenceMySqlAcceptanceTest` 的 5 项验收：并发登记只生成一份审批任务、并发批准只投递一次且患者隔离、审批回滚同步恢复任务/会话/审计、档案 JSON 与处方字段的读写及回滚、工具审计完整运行状态的写入和回滚（含 `IDEMPOTENT_REPLAY`、`INVALID_TOOL_INPUT`、`TOOL_ACCESS_DENIED`、`RESUME_CONTEXT_UPDATED`）。覆盖中文与补充字符、时间和 NULL；使用真实 Service、Mapper 和 Spring 事务，不启动 Nacos、RabbitMQ 或模型，不涉及 PoC。

普通 Maven 测试默认跳过这组外部依赖验收；统一入口注入 `AI_TEST_MYSQL_ENABLED=true` 和 `AI_TEST_DOCTOR_MYSQL_URL`，只允许连接 `127.0.0.1` 的 `doctor_assistant` 库。测试使用唯一合成身份，不自行建表或清空数据。入口逐项检查执行结果，跳过不算通过；报告写入本次私有临时目录的 `summary.json` 和 `reports/doctor-assistant-agent`。这组验收验证新系统运行中的重试与回滚，不承接历史业务版本或旧异步任务。

### 完整应用启动冒烟

从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --suite application-smoke --module doctor-assistant-agent
```

`DoctorApplicationSmokeTest` 启动真实 `DoctorAssistantAgentApplication`，完整扫描内部组件、绑定运行配置、注册工具与平台 Agent；不替换内部 Service/Mapper，不启用全局延迟初始化或循环依赖。通过随机端口的真实 `/actuator/health` 验证整体及隔离 MySQL 的 `db` 状态均为 `UP`。正常关闭后检查 HTTP 端口可重新绑定、Hikari 连接池关闭、本次新增的追踪导出线程在 5 秒内退出。

启动冒烟关闭 Nacos、Milvus 初始化、Redis 健康探测和远程日志输出，其余外部客户端地址限定本机；不发起模型推理，也不执行医生业务任务。它不证明真实模型、Redis、Milvus 或跨服务闭环可用，不覆盖进程恢复，不改 PoC。启用变量沿用持久化验收，普通 Maven 默认跳过，统一入口检查零跳过。


### 医生知识链路 HTTP 验收

从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --suite knowledge-http --module doctor-assistant-agent
```

`DoctorKnowledgeHttpAcceptanceTest` 启动完整医生主应用，通过真实 `ActionExecutor → ToolRegistry → HealthKnowledgeService → KnowledgeBaseClient` 调用独立知识库应用的 HTTP 接口，知识库使用隔离 MySQL 与 RAGFlow HTTP 替身。内部 Service、工具执行器和客户端均不替换，审核及撤销通过知识库真实治理 HTTP 接口完成。

验收使用同一问题依次验证未审核不可见、审核后证据可见、错误服务身份失败、RAGFlow 认证失败与超时降级、故障恢复、撤销后不重放旧证据；同时验证患教安全提示与知识证据的区别。成功证据仍标记 `AGENT_INTERNAL`，失败仅返回工具错误，不携带上次成功的知识内容。

统一入口注入仅本机可用的 `AI_TEST_KB_FIXTURE_FILE` 私有描述文件，包含临时服务地址、合成凭据和独立合成知识库；每次验收使用新 fixture，测试结束的撤销不反向恢复。普通 Maven 默认跳过。这里验收医生工具到知识库的真实 HTTP、发布治理和故障边界，不执行模型推理、患者会话或医生审批流程，不代表真实 RAGFlow 质量评测、跨服务全流程或进程重启恢复；PoC 保持不动。
