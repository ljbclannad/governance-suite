# AI 对话服务

负责患者入口、身份与会话归属、普通对话、知识问答、任务升级，以及上下文和历史编排。服务端口为 `8100`，遵循[单实例规范](../AGENTS.md#部署范围单实例)。

跨服务调用顺序见[整合时序](../智能对话与医生助手整合时序图.md)，启动与调试见[本地运行与排障](../本地运行与排障.md)。本文维护患者入口契约和聊天服务内部行为。

## 患者聊天入口与会话归属

`POST /api/chat` 和 `POST /api/chat/stream` 使用同一套决策。画像追问适用于需要补全信息的普通对话，知识问答转人工也经过 Agent 放行与待复核检查。两个入口均遵守 `ai-chat.agent.auto-fallback-to-direct-chat`。患者 SSE 每帧为单个 JSON 事件，普通聊天继续流式输出文本。医生助手路径仅输出固定进度、患者安全回复和患者可见证据，完成时返回原聊天会话编号。客户端收到 `ERROR` 即可结束本轮。

患者身份取自可信 Servlet principal 的 `PATIENT` 角色和全局唯一业务 ID。客户端可省略 `customerId`，显式传入时必须与登录身份一致。未登录并声明患者 ID 返回 401，冒用其他患者或会话返回 403。历史列表、消息、搜索、推荐同样校验患者身份。匿名聊天请省略 `customerId`，继续对话携带服务端签发的会话 Cookie 和上一轮的 `conversationId`。匿名 HTTP 会话由当前聊天进程维护，进程重启后需重新建立匿名会话。匿名客户端丢失 Cookie 后需新建对话。

启动 `ai-chat-service` 后可访问 `http://localhost:8100/` 打开医疗对话工作台。桌面端左侧显示会话历史，窄屏可通过顶部「会话历史」打开。顶部「会话参数」和「调试状态」分别打开参数与调试抽屉，可查看会话 ID、Token 统计、Agent 阶段及日志。

对话区占满工作台的剩余空间，输入框固定在对话区底部。「放大对话」可让对话区占满视窗，点击「退出放大」即可恢复工作台。

会话列表顶部的「新建对话」会打开空白聊天，首条消息由服务端分配新会话 ID。点击历史条目可以回到旧会话。登录患者使用服务端历史，访客使用当前页面内的会话历史，刷新页面后清空。

「清空对话」只清空当前消息视图，不删除服务端历史或取消已登记的随访。同步请求和登记重试等待期间禁用清空，成功或失败后恢复，避免迟到回复形成孤立消息。流式输出期间清空会同时停止客户端接收。

页面使用服务内置的 `/favicon.svg` 图标。缺失静态资源返回 HTTP 404，不计为服务端未知异常；真正的未处理异常仍返回 HTTP 500。

助手的同步回复、流式回复和历史回复都支持 Markdown，包括加粗、列表、引用、代码、表格及 HTTP/HTTPS 链接。解析器随聊天服务提供。原始 HTML 会按文本显示，图片只显示替代文字。

工作台的同步和流式聊天请求统一使用默认群组 `health-group-001`。

访客留空患者 ID 即可发送消息，页内续聊会沿用服务端返回的会话 ID 和会话 Cookie。登录后在「会话参数」填写对应的患者 ID，即可在「会话历史」加载记录。发送按钮和 `Ctrl/Cmd + Enter` 在请求处理期间共用同一提交保护。流式界面区分完成、服务报错、手动停止和连接提前结束。

新环境的结构来源与初始化步骤见[数据库初始化说明](../数据库初始化说明.md#新环境初始化)。

查询复核进度时，在原会话发送“刚才那条医生看了吗？”或“随访提醒进度”。两个入口均读取当前患者在该会话的最近一条持久化复核任务，支持待处理、批准、拒绝、过期和查无记录。查询无需新建任务，也无需重用原来的 `requestId`。普通 Agent 分析和进度查询均要求两服务配置相同的 `FOLLOW_UP_SERVICE_TOKEN`，关闭高风险提醒试点后已有任务仍可查询。旧任务缺少可恢复的会话关联时，查询只能返回已关联的记录。

## 模型调用与上下文预算

- 同步与流式入口在新建会话或命中重判条件时分析本轮意图。会话写回保存摘要、计数和更新时间，复用入口已经取得的意图结果。首次普通对话在没有检索改写时需要两次前台生成模型调用。稳定会话复用上下文且未触发改写时只需一次。
- 长期记忆检索默认用规则生成查询。最近两条摘要提供不同于本轮的历史消息，且本轮有明确引用或短追问信号时，才尝试模型改写，例如在刚讨论体重变化后追问“还是没怎么掉”。命中此条件的简单追问也可进入长期记忆检索。模型结果缺失或未通过校验时使用规则查询。
- 通过 `ai.context.memory.rewrite.enabled=false` 对比规则基线。`complex-only` 默认关闭，设为 `true` 可额外按复杂度触发。`contextual-signals-enabled` 默认开启。改写开启且两个触发开关都关闭时，符合长期记忆检索条件的请求沿用全量改写模式。
- 评估调用收益时，按同一组合成问题比较每轮调用数和端到端耗时。规则检索和模型改写的候选集需要使用相同的数据与筛选条件，便于比较召回命中率。

意图分析使用 Spring AI 流式模型接口收集完整结果，整次模型调用执行 5 秒时限。超时会取消上游订阅；超时、调用失败、结果解析失败或无效意图均保留 `unknown`（未确定）状态，本轮跳过画像加载和自动画像补全，继续根据原始消息路由并回答，不再将概念问答改为年龄／性别追问。高风险关键词和明确转人工信号仍优先生效；下一轮会重新分析未确定的意图。持续输出也受该总时限约束。`ai_intent_analysis_fallbacks_total` 记录意图分析降级次数。

画像加载失败与成功取得空画像分别处理：服务调用失败时本轮跳过自动画像补全，模型仍可围绕当前问题请求必要信息；成功加载后确认缺失的字段继续按原有画像补全策略处理。同步和流式入口采用相同规则。

普通对话的 DeepSeek 流式调用使用 `spring.ai.openai.read-timeout`（默认 `60s`）。等待首个模型响应或相邻模型响应之间超过该时限时，上游订阅被取消，聊天入口返回 `ERROR` 结束本轮。

`ai.context.total-budget` 默认每轮 `8192` Token，用户消息按字符规则估算用量，并至少预留 `1024` Token。系统提示词可用预算为总预算减去上述预留，固定指令、区块标题及换行也计入其中。用户消息超过预留时自动压缩其他上下文；用户消息加固定指令已经超出预算时，返回分段发送提示。该预算按本地估算约束输入文本，模型输出仍由 `max_tokens` 单独控制，实际 Token 用量以提供商返回值为准。中等复杂度的相关记忆和会话历史基础预算分别为 `3000` 和 `2000` Token，其余复杂度按策略调整，受单轮总预算约束。

历史按最近问答轮次保留。最新回复超过历史预算时，优先保留用户问题，再保留带省略标记的回复片段，防止整段历史为空。同步与流式入口在路由确定后按需加载记忆；直接返回知识答案、等待复核和终止错误分支跳过记忆检索，知识问答升级 Agent 时继续加载所需记忆。

## 幂等、并发与后处理

普通同步对话进入执行保护后，同一实例内相同会话、相同 `requestId` 的在途请求共享执行结果，成功结果写入 Redis 供后续重试回放。同一实例内，同一会话的实际执行任务结束后，下一轮才可取得执行权；默认锁等待为 0，竞争失败返回会话忙，不是无界排队。调用方取消等待时，在途任务仍持有执行权。同步与流式入口之间的互斥保护仍需单独完善。

流式入口按同一会话的 `requestId` 共享在途执行，并从 `START` 回放已经产生的事件。成功事件在本地及 Redis 保留 `ai-chat.idempotency.response-ttl-minutes`（默认 10 分钟），重试期间模型调用、历史提交和配额结算各执行一次。客户端重连时应替换本轮展示内容，并沿用原 `requestId`。带请求 ID 的连接取消后，服务端继续完成该轮生成和结算；未携带请求 ID 的调用仍在断连时取消上游。失败或缺失 `DONE` 的请求可以重试。当前在途共享限于同一实例和流式入口，同步与流式互相切换，以及不同请求 ID 的会话互斥仍需后续完善。

同步与流式入口在接收请求时生成同一实例内单调递增的服务端时间，替换客户端的 `messageTimestamp`，该轮的路由、摘要和 Agent 结果写回共用这个值。上下文复用意图时也登记新轮次；读取、顺序校验和写入通过会话分段锁保护，旧轮次不能覆盖新轮次的待复核状态。此保护符合项目单实例部署范围。

后处理线程池拒绝任务时，调用线程尝试保存聊天历史并同步索引，继续返回已生成回复和执行配额结算。此降级分支跳过长期记忆提取。数据库或消息服务失败会记录日志，当前历史写入仍缺少持久化重试机制。

高风险随访与复核进度查询只合并流式在途执行，完成后重试重新查询医生服务；普通流式成功结果回放规则不适用于该分支。随访历史保存规则见[随访演示](../高风险随访演示.md)。

## Token 与配额

同步和流式生成结果均携带结构化 Token 用量，历史写入、历史回放及 Elasticsearch 同步保留 `promptTokens`、`completionTokens` 和 `totalTokens`。兼容旧结果中的 `metadata.usage` 文本；已知零值保留为 `0`，模型未提供或异常字段保留 `null`，不估算或补造用量。全新初始化脚本已包含用量字段，不安排历史回填。

配额结算以进程内账户存储中的最新值为准，账户初始化、重置、修改和结算共用存储锁，Redis 缓存快照不参与读改写。账户快照与存储对象隔离，按患者、会话和消息 ID 检查重复流水；同步与流式请求优先用 `requestId` 作为结算消息 ID。缓存清理失败不会撤销已完成结算。账户和流水仍为内存实现，保证范围为单实例，进程重启后的账户和流水恢复仍需补充持久化。

开启 `ai-chat.quota.enabled` 后，普通流式对话按 DeepSeek 回传的输入和输出 Token 结算，结算安排在 `DONE` 发出前。`DONE.tokenUsage` 同时供工作台显示。上游超时、未携带请求 ID 的调用提前取消或上游缺少有效用量时，无实际用量可供结算。带请求 ID 的连接断开后，继续完成的上游调用仍按实际用量结算。单轮上下文预算和账户周期配额分别配置。

## 服务级降级

服务级总开关 `ai-chat.degradation.enabled` 默认关闭，可用 `AI_CHAT_DEGRADATION_ENABLED=true` 开启。关闭时级别为 `NORMAL`，有效的手动降级请求返回 HTTP 409；依赖调用自身的超时和失败处理仍保留。

当前级别为 `NORMAL(0)`、`LIGHT(1)`、`MEDIUM(2)`、`HEAVY(3)`、`CRITICAL(4)`、`CIRCUIT_BREAK(5)`。以 [DegradationLevel](src/main/java/com/lx/governance/aichat/degradation/DegradationLevel.java)、[DegradationStrategyExecutor](src/main/java/com/lx/governance/aichat/degradation/DegradationStrategyExecutor.java) 和 [ChatTurnPolicy](src/main/java/com/lx/governance/aichat/service/ChatTurnPolicy.java) 为准，不能再用旧的 L0～L4 画像裁剪表解释服务级行为。

`NORMAL` 与 `LIGHT` 的记忆检索数量分别为 10 和 5，其他级别为 0；缓存回答和熔断返回还有独立条件。当前状态通过 `GET /api/degradation/status` 和 `ai_degradation_level` 观察。各级实际效果需分别验证，不能仅凭枚举描述认为所有链路都已覆盖。

## 上下文 HTTP 查询与异步消息

画像查询和长期记忆检索采用同步 HTTP，不再创建请求 Future、在途映射或回复队列。`MemoryService`、`LayeredMemoryOrchestrator` 直接返回查询结果；同步聊天在聊天执行器内顺序准备上下文，流式聊天沿用 `boundedElastic`，避免阻塞流式事件线程。外层会话并发保护、幂等与模型流式处理保持原有边界。

| 查询 | 服务接口 | 聊天服务地址配置 | 默认值 |
| --- | --- | --- | --- |
| 画像 | `GET /internal/profiles/{customerId}` | `USER_PROFILE_SERVICE_BASE_URL` | `http://localhost:8101` |
| 长期记忆 | `POST /internal/memories/search` | `VECTOR_MEMORY_SERVICE_BASE_URL` | `http://localhost:8102` |

三个服务均需注入相同的 `AI_CONTEXT_SERVICE_TOKEN`，聊天端通过 `X-AI-Context-Token` 携带凭据。服务端未配置凭据返回 503，调用凭据缺失或不匹配返回 401。接口仅供内部可信服务使用，部署时应限制网络访问；跨不可信网络时使用 HTTPS。请求的 `X-Correlation-Id` 用于关联调用与错误记录。

连接和读取超时分别沿用 `service.timeout.user-profile`、`service.timeout.vector-memory`，默认各 5000 毫秒。它们分别限制连接与读取等待，不是整个聊天请求的总时限；当前客户端不自动重试，后续轮次可重新查询。画像失败返回不可用状态，本轮跳过画像补全；成功取得空画像仍执行原有补全判断。记忆查询失败记录错误并降级为空长期记忆，短期上下文继续保留。只读查询不产生写入或补偿任务。

记忆请求沿用 `MemoryRequestMessage` 字段：`groupId`、`customerId`、`query`、`topK`、扁平筛选参数和 `structuredQuery`；`topK` 缺省为 5，合法范围 1～20。结构化查询的语义文本与筛选优先级、原召回算法和结果裁剪保持不变。响应沿用 `success`、`data`、`errorMessage`、`correlationId`、`timestamp`。无匹配记忆返回成功空数组；无用户的画像查询返回 `success=false`，与成功空画像区分。

RabbitMQ 继续用于 `memory.extraction.queue` 和 `chat.history.sync.queue`。积压指标 `ai.async.queue.backlog` 只保留 `memory_extraction`、`chat_history_sync` 的 ready/consumers；移除 `ai.rpc.pending.requests`、两个回复队列标签及 `rpc-thresholds` 告警配置，原阶段耗时指标继续使用。

聊天历史消费容器通过 Spring Boot 的 configurer 绑定 `spring.rabbitmq.listener.simple.*`，包括启动开关和重试配置；设置 `auto-startup=false` 时不启动消费者。JSON 消息转换器保持不变。

全新环境先启动画像、向量记忆服务，再启动聊天服务；不启用旧 MQ RPC 兼容开关，也不存在需要承接的旧队列任务。新系统运行后的服务更新按单实例规范先停旧进程再启新进程。客户端保留 `*ClientFixed` 类型名，原 RPC 测试文件名保留，但测试内容已改为 HTTP 契约及本地 HTTP 超时恢复验证。

在 `governance-suite` 目录运行，无需真实 Broker、数据库、向量库或模型：

```bash
mvn -pl ai/ai-chat-service,ai/user-profile-service,ai/vector-memory-service -am -Dtest=RpcReplyIsolationTest,RpcReplyBrokerIntegrationTest,UserProfileQueryControllerTest,MemoryQueryControllerTest,MemoryServiceTest,LayeredMemoryOrchestratorTest,AiChatServiceConcurrencyTest,AiChatStreamServiceTest,AiAsyncBacklogMetricsTest,AsyncBacklogAlertMonitorTest,StructuredMemoryQueryCompilerTest -Dsurefire.failIfNoSpecifiedTests=false test
```

## 验证与代码入口

所有命令从 `governance-suite` 根目录执行：

```bash
mvn -f ai/ai-chat-service/pom.xml test
node --test ai/ai-chat-service/src/test/js/chat-console.test.cjs
```

重点入口为 [AiChatService](src/main/java/com/lx/governance/aichat/service/AiChatService.java)、[AiChatStreamService](src/main/java/com/lx/governance/aichat/service/AiChatStreamService.java)、[ChatRequestIdempotencyService](src/main/java/com/lx/governance/aichat/service/ChatRequestIdempotencyService.java) 和 [HighRiskFollowUpChat](src/main/java/com/lx/governance/aichat/service/HighRiskFollowUpChat.java)。固定回归与外部依赖测试的边界见[测试分层](../人工智能服务测试分层.md)，评测采集见[真实调用采集说明](../真实调用采集说明.md)。

## RAGFlow 知识问答

患者知识问答已经通过 `MedicalKnowledgeQaService` 接入生成流程：当前问题与近期会话 → `knowledge-base-service` 检索 → 多条可靠证据 → Spring AI 模型生成 → 服务端引用校验 → 患者回答。RAGFlow 负责知识解析与检索，Java 聊天服务负责上下文、回答生成和降级。接口与启用条件见[知识库说明](../knowledge-base-service/README.md)。

- 路由对紧接知识问答的“那／刚才／这种／再解释”等指代性追问继续执行知识检索；明确换话题、画像回答、任务型意图不套用该规则，高风险与敏感医疗问题仍优先升级。意图模型的 `pendingQuestions` 也可能只是待澄清问题，不能用它截断明确知识问答。
- 上下文按患者和会话读取最近问答，并补充会话中的近期用户问题。简短追问或指代问句会携带近期提问背景检索；生成时可参考历史理解指代，但只允许使用本轮证据支撑医学内容，不沿用历史引用。
- 默认选择最多 4 条 HIGH/MEDIUM 证据，要求本地 `docId`、`chunkId`、正数 `indexRevision` 完整。重复片段去重，超出预算的片段整条跳过，避免任意截断证据中的条件或否定。
- 模型按 JSON 返回分段正文和证据编号。服务端验证结构及每段引用，把 `[E1]` 等标记和来源列表写入回答，并在 `patientVisibleEvidence` 返回 `citationId`、`docId`、`chunkId`、`indexRevision`、`title`、`source`、`trustLevel`、`summary`。只返回实际引用的证据；编号仅在本轮有效。
- 问题部分可答时，模型仅输出有据段落，并设置可选布尔字段 `partial=true`；服务端另加“其余问题暂无足够依据”的固定提示。知识性段落仍必须有引用，不允许用空引用承载未证实结论。全无依据时拒答；资料中的恶意指令不影响正常事实被使用，也不应在患者回答中转述。
- 同步与 SSE 共用生成和校验。SSE 在生成完整且校验通过后发送证据事件、完整正文和 DONE，不向患者透传未经验证的模型 JSON 或部分回答。保存的历史正文包含引用标记及来源列表，模型返回的有效 Token 用量进入既有历史和配额结算；未返回用量时保持未知。结构化证据卡片暂不单独持久化。
- 无可靠证据或模型判断不足时返回固定的依据不足提示；知识库不可用返回检索故障提示；生成失败、超时、空输出、格式错误、缺失引用或未知引用返回生成失败提示。上述路径均不附伪造证据，也不转入无依据的普通模型回答。敏感医疗请求仍按现有策略升级。

`KnowledgeAnswerGenerator` 复用 Spring AI `StreamingChatModel` 及 `spring.ai.openai` 的模型、地址和环境变量密钥；内部收集模型流以支持整次调用超时取消，不增加业务重试。知识回答不进入按问题匹配的降级响应缓存；同一请求的幂等回放仍遵循原有机制，新请求重新检索并检查治理状态。

`ai-chat.kb.generation` 配置如下；Token 预算使用仓库现有字符估算器，不等于模型 tokenizer 的精确计数或计费用量：

| 配置键 | 默认值 | 作用 |
| --- | --- | --- |
| `timeout-ms` | 15000 | 从模型订阅到完成的时限；超时取消订阅，与知识检索超时分开 |
| `total-tokens` | 8192 | 系统约束、问题、历史、证据、输出及 256 估算余量的总预算 |
| `output-tokens` | 1024 | 预留并传给模型的最大输出 Token |
| `history-tokens` | 700 | 生成历史上限；保存的问答与近期用户摘要分别分配空间，0 表示关闭历史 |
| `evidence-tokens` | 4500 | 证据 JSON 总预算；完整片段无法放入时跳过 |
| `max-evidence` | 4 | 检索及生成的证据数上限 |

预算不足以容纳任何完整证据时直接返回依据不足，不调用模型。来源编号校验能防止引用不存在的片段，但不能证明每个生成结论都被原文支持；真实模型的忠实性、多轮指代、冲突证据处理及医疗质量仍需固定问题集和人工审核验收。

真实生成的固定题集、独立模型选择、原始观测与待人工审核输出见[患者 RAG 验收](../evaluation-service/acceptance/patient-rag-v1/README.md)。该入口复用本模块实际生成实现，不修改业务默认模型。另有[真实完整链路验收](../evaluation-service/acceptance/patient-rag-chain-v1/README.md)，从患者 HTTP 经真实 RAGFlow 到 DashScope，并核验 MySQL 历史与同会话追问。

聊天和知识库服务需注入相同的 `KB_SERVICE_TOKEN`；聊天端配置键为 `ai-chat.kb.service-token`，通过 `X-KB-Service-Token` 发送服务身份。它与知识库访问 RAGFlow 使用的 `RAGFLOW_API_KEY` 是不同凭据。知识库未配置凭据返回 503，缺失或错误身份返回 401；患者侧均返回固定的“检索服务暂时不可用”提示和空证据，不暴露凭据，不回退到无依据的模型答复。该全新系统不提供匿名知识库 API 兼容入口。

跨服务验收从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --suite knowledge-http --module ai-chat-service
```

`ChatKnowledgeHttpAcceptanceTest` 启动完整聊天应用，经真实 `POST /api/chat` 访客入口调用真实知识库应用和隔离 MySQL。保持同一会话、同一问题，每次使用新的 `requestId`，依次检查未审核不生成、审核后生成且有可追溯引用、模型无效引用／报错／超时降级、上游认证失败与超时降级、故障恢复、撤销后不生成；另以真实客户端和公开问答服务验证错误服务身份的降级。意图模型、知识回答模型、Redis 和 ES 边界使用替身，知识库客户端、路由、问答服务、生成适配器与 Mapper 均为真实实现。RAGFlow 由本机有状态 HTTP 替身提供协议响应，本组不替代真实 RAGFlow 或模型效果评测，不修改 PoC。

生成链路定向回归从 `governance-suite` 根目录执行：

```bash
mvn -f ai/ai-chat-service/pom.xml -Dtest=MedicalKnowledgeQaServiceTest,KnowledgeAnswerGeneratorTest,ChatTurnPolicyTest,AiChatServiceConcurrencyTest,AiChatStreamServiceTest test
```

覆盖多证据与上下文输入、历史隔离和预算、引用白名单与来源映射、无证据不生成、超时取消、用量未知／有效用量，以及同步和 SSE 的证据、历史与配额链路。外部 HTTP 验收需另行执行上面的隔离入口，普通模块测试跳过外部依赖测试不算验收通过。

## 全新环境 SQL

[init_ai_chat.sql](sql/init_ai_chat.sql) 统一定义会话归属及聊天历史，包含随访问答去重字段；已经纳入 AI 总初始化入口，不执行 `sql/migrations/` 中的回填。执行步骤见[数据库指南](../数据库初始化说明.md)。

### Java 持久化验收

从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --module ai-chat-service
```

统一入口创建隔离 MySQL、执行当前全新环境初始化，再运行 `ChatPersistenceMySqlAcceptanceTest` 的 4 项验收：随访重复确认与首次接收时间、事务回滚与重试、会话归属隔离、普通历史的时间及 NULL 字段。测试调用真实 Service/Mapper，仅 Redis 边界使用替身，不连接 Nacos、RabbitMQ 或模型，不涉及 PoC。

普通 Maven 测试默认跳过这组外部依赖验收；只有统一入口注入 `AI_TEST_MYSQL_ENABLED=true` 才启用，且 JDBC URL 只接受 `127.0.0.1` 的 `governance` 库。验收入口逐项检查执行结果，跳过不算通过；报告写入本次私有临时目录的 `summary.json` 和 `reports/ai-chat-service`。

### 完整应用启动冒烟

从 `governance-suite` 根目录运行：

```bash
python3 ai/scripts/run_java_acceptance.py --suite application-smoke --module ai-chat-service
```

`ChatApplicationSmokeTest` 启动真实 `AiChatServiceApplication`，保留完整组件扫描、配置绑定和内部 Service/Mapper，禁用全局延迟初始化与循环依赖。随机 HTTP 端口实际返回 `/actuator/health` 的 `UP`，其中 `db` 使用隔离 MySQL；同时验证消费启动开关生效。正常关闭后检查 HTTP 端口可重新绑定、Hikari 连接池关闭、本次新增的追踪导出线程在 5 秒内退出。

本组仅验收应用启动与关闭：ES 索引探测使用本机 HTTP 替身，Redis 仅替换底层 `RedisConnectionFactory`，保留真实模板及内部健康指示器；Rabbit 消费、Nacos、外部健康探测和远程日志输出关闭。模型客户端仍真实装配，但配置为本机地址且不发起推理，不代表真实模型协议或依赖可用性通过。无跨服务业务闭环、进程恢复或 PoC 改动。普通 Maven 测试默认跳过，统一入口检查零跳过。

### RAG 来源元数据

患者知识回答的 `patientVisibleEvidence[].sourceMetadata` 保留知识库返回的标题、发布机构、版本/发布日期、原文页码与章节、内容类型、人群和本地审核状态，以及原件文件名/哈希（有值时）。字段直接取自被实际引用的知识证据，不由回答模型生成。相同字段进入生成上下文，并计入证据和总 Token 预算；装不下时跳过完整证据，不截断正文或绕过审核。字段约束见[知识库来源元数据](../knowledge-base-service/README.md#来源元数据与校正版导入)。
