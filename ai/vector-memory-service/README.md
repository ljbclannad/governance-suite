# 向量记忆服务

`vector-memory-service` 是 AI 记忆系统中的长期记忆中枢，负责：

- 长期记忆提取与候选态治理
- lifecycle 写入决策、衰减、归档、压缩治理
- Redis / Milvus / MySQL 三路召回
- 结果去重与语义 rerank
- 候选态转正、冲突审核、治理回放与审计留痕

服务默认端口：`8102`

## 模块定位

在 AI 主链路中，这个服务主要承接两类请求：

1. `ai-chat-service` 在回复完成后发来的记忆提取请求
2. `ai-chat-service` 在对话生成前发来的长期记忆检索请求

对应入口见：

- 异步提取及旧 MQ 兼容监听器：[VectorMemoryMessageListener.java](src/main/java/com/lx/governance/vectormemory/listener/VectorMemoryMessageListener.java)
- 提取应用服务：[MemoryExtractionService.java](src/main/java/com/lx/governance/vectormemory/application/ingestion/MemoryExtractionService.java)
- HTTP 查询入口：[MemoryQueryController.java](src/main/java/com/lx/governance/vectormemory/controller/MemoryQueryController.java)
- 查询协议适配：[MemoryQueryService.java](src/main/java/com/lx/governance/vectormemory/application/retrieval/MemoryQueryService.java)
- 检索应用服务：[MemoryRetrievalService.java](src/main/java/com/lx/governance/vectormemory/application/retrieval/MemoryRetrievalService.java)

## 当前分层

本模块已从“单个 `service` 包堆叠全部能力”调整为按职责分层：

```text
com.lx.governance.vectormemory
├── application
│   ├── governance   # 审核、治理、死信等应用编排入口
│   ├── ingestion    # 记忆提取应用入口
│   └── retrieval    # 长期记忆检索应用入口
├── domain
│   ├── candidate    # 候选态、冲突、合并、转正规则
│   ├── lifecycle    # retention / decay / compaction / ingestion policy
│   └── retrieval    # 检索过滤、去重、rerank 等领域策略
├── integration
│   ├── ai           # DeepSeek / embedding / BGE rerank 适配
│   └── storage      # Redis / Milvus 等存储适配
├── support
│   └── observability # 审计与指标
├── controller
├── listener
├── mapper
├── dto
├── entity
└── task
```

分层约束：

- `application` 负责流程编排，不承载底层存储细节
- `domain` 放业务规则、策略和领域对象
- `integration` 负责外部依赖适配
- `support` 放审计、指标等横切能力

## 核心流程

### 1. 记忆提取

链路：

`ai-chat-service`
-> `memory.extraction.queue`
-> `VectorMemoryMessageListener`
-> `MemoryExtractionService`
-> `DeepSeekService`
-> `MemoryLifecycleIngestionPipeline`
-> `CandidateMemoryService`

说明：

- 本服务按“单轮用户消息 + 单轮 AI 回复”提取长期记忆
- 模型输出不会直接进入正式长期记忆
- 结果会先经过 lifecycle 写入决策，再进入候选态
- 候选态经过命中累计、冲突检测和审核后再转正
- 正式记忆支持后续 decay / archive / delete / compaction 治理

关键类：

- [MemoryExtractionService.java](src/main/java/com/lx/governance/vectormemory/application/ingestion/MemoryExtractionService.java)
- [DeepSeekService.java](src/main/java/com/lx/governance/vectormemory/integration/ai/DeepSeekService.java)
- [MemoryLifecycleIngestionPipeline.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryLifecycleIngestionPipeline.java)
- [CandidateMemoryService.java](src/main/java/com/lx/governance/vectormemory/domain/candidate/CandidateMemoryService.java)

### 2. 长期记忆检索

链路：

`ai-chat-service`
-> `POST /internal/memories/search`
-> `MemoryQueryController`
-> `MemoryQueryService`
-> `MemoryRetrievalService`
-> Redis / Milvus / MySQL Keyword
-> 去重
-> rerank

HTTP 调用需要 `AI_CONTEXT_SERVICE_TOKEN`；接口、超时、失败语义和旧 MQ 迁移开关见[上下文查询说明](../ai-chat-service/README.md#上下文-http-查询与异步消息)。记忆提取继续通过 RabbitMQ 异步执行。

当前检索策略：

- Redis 最近记忆召回
- Milvus 向量召回
- MySQL 关键词召回
- 多路结果合并去重
- 按配置执行 `full` / `partial` rerank

关键类：

- [MemoryRetrievalService.java](src/main/java/com/lx/governance/vectormemory/application/retrieval/MemoryRetrievalService.java)
- [MemoryDeduplicationService.java](src/main/java/com/lx/governance/vectormemory/domain/retrieval/MemoryDeduplicationService.java)
- [MemoryRerankService.java](src/main/java/com/lx/governance/vectormemory/domain/retrieval/MemoryRerankService.java)
- [StructuredMemoryQueryCompiler.java](src/main/java/com/lx/governance/vectormemory/domain/retrieval/StructuredMemoryQueryCompiler.java)

## 数据分层

### MySQL

负责保存：

- 正式长期记忆
- 候选记忆
- 冲突记录
- 审核审计记录
- lifecycle 事件记录

相关 Mapper：

- [AiGroupMemoryMapper.java](src/main/java/com/lx/governance/vectormemory/mapper/AiGroupMemoryMapper.java)
- [AiGroupMemoryCandidateMapper.java](src/main/java/com/lx/governance/vectormemory/mapper/AiGroupMemoryCandidateMapper.java)
- [AiGroupMemoryConflictMapper.java](src/main/java/com/lx/governance/vectormemory/mapper/AiGroupMemoryConflictMapper.java)
- [AiGroupMemoryLifecycleEventMapper.java](src/main/java/com/lx/governance/vectormemory/mapper/AiGroupMemoryLifecycleEventMapper.java)

### Milvus

负责保存正式长期记忆的向量，用于语义检索。

相关类：

- [VectorStoreService.java](src/main/java/com/lx/governance/vectormemory/integration/storage/VectorStoreService.java)
- [MilvusVectorStoreConfig.java](src/main/java/com/lx/governance/vectormemory/config/MilvusVectorStoreConfig.java)

### Redis

负责：

- 最近记忆缓存
- 内容去重索引

相关类：

- [RedisMemoryIndexService.java](src/main/java/com/lx/governance/vectormemory/integration/storage/RedisMemoryIndexService.java)

## 当前实现重点

### Lifecycle 写入管道

当前写入治理已经从“直接进候选表”演进为显式 pipeline：

- 抽取结果类型归一化
- 噪声过滤
- worthiness 评估
- Redis 快速去重
- 输出统一 `MemoryLifecycleDecision`
- 对每次决策记录 reason code 和 lifecycle event

相关类：

- [MemoryLifecycleIngestionPipeline.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryLifecycleIngestionPipeline.java)
- [MemoryWorthinessEvaluator.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryWorthinessEvaluator.java)
- [MemoryNoiseFilter.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryNoiseFilter.java)
- [MemoryLifecycleDecision.java](src/main/java/com/lx/governance/vectormemory/dto/MemoryLifecycleDecision.java)

### 候选态治理

候选创建与后续自动确认分为两个阶段：

1. 首次创建候选时，与活跃候选及正式记忆检测语义冲突；发现冲突则登记为 `CONFLICT` 并记录冲突对象，否则登记为 `CANDIDATE`。
2. 再次命中已有候选时，先强化命中数、置信度和来源信息；本次累积命中数大于 `5` 且本次抽取置信度不低于 `0.8`，才进入自动确认判断。该阶段重新匹配正式记忆；没有匹配项时转正，有匹配项时按下表处理。

| 与正式记忆的关系及类型 | 自动确认阶段的处理 |
| --- | --- |
| 完全等价或近似等价 | 吸收到已有正式记忆，关联该记录 |
| 冲突的 `PREFERENCE`、`DIET` | 以新偏好更新已有正式记忆 |
| 冲突的 `ALLERGY`、`MEDICATION`、`OTHER` | 追加版本，保留历史记录 |
| 冲突的 `SYMPTOM` | 按时间窗口追加症状记忆 |
| 其他需人工判断的冲突 | 转入 `CONFLICT`，等待人工审核 |
| 可共存的非等价记忆 | 追加版本 |

首次登记为 `CONFLICT` 不代表后续只能人工处理；重复命中达到上述条件后，仍会进入按类型决策的自动确认流程。候选创建、强化、冲突、转正、拒绝等操作保留相应生命周期事件或审核记录。

相关类：

- [CandidateMemoryService.java](src/main/java/com/lx/governance/vectormemory/domain/candidate/CandidateMemoryService.java)
- [CandidateMemoryReviewService.java](src/main/java/com/lx/governance/vectormemory/application/governance/CandidateMemoryReviewService.java)
- [MemoryConflictResolver.java](src/main/java/com/lx/governance/vectormemory/domain/candidate/MemoryConflictResolver.java)
- [MemoryConflictResolution.java](src/main/java/com/lx/governance/vectormemory/domain/candidate/MemoryConflictResolution.java)

### 类型归一化

当前已统一以下口径：

- 模型抽取分类：`preference / health / goal / fact / context`
- 中文管理/DSL 分类：如“偏好 / 健康 / 事实 / 上下文”
- 内部标准类型：`PREFERENCE / SYMPTOM / ALLERGY / MEDICATION / DIET / OTHER`

相关类：

- [MemoryTypeNormalizer.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryTypeNormalizer.java)
- [MemoryType.java](src/main/java/com/lx/governance/vectormemory/enums/MemoryType.java)

### Embedding 复用

为减少重复调用 embedding 模型，当前已支持：

- 去重阶段预生成候选内容 embedding
- rerank 阶段优先复用去重阶段产出的 embedding cache

相关类：

- [EmbeddingService.java](src/main/java/com/lx/governance/vectormemory/integration/ai/EmbeddingService.java)
- [MemoryDeduplicationService.java](src/main/java/com/lx/governance/vectormemory/domain/retrieval/MemoryDeduplicationService.java)

### Retention / Decay / Archive / Compaction

正式记忆已支持生命周期维护：

- 按记忆类型应用默认 retention policy
- 扫描低价值、过期、已归档记忆
- 支持仅降权的 `DECAYING`
- 支持归档后不参与默认召回
- 支持高频证据压缩成摘要记忆
- 删除时同步清理 MySQL / Milvus / Redis

相关类：

- [MemoryRetentionPolicy.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryRetentionPolicy.java)
- [MemoryDecayService.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryDecayService.java)
- [MemoryCompactionService.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/MemoryCompactionService.java)
- [ConfirmedMemoryMaintenanceService.java](src/main/java/com/lx/governance/vectormemory/domain/lifecycle/ConfirmedMemoryMaintenanceService.java)
- [MemoryLifecycleMaintenanceTask.java](src/main/java/com/lx/governance/vectormemory/task/MemoryLifecycleMaintenanceTask.java)

### 可观测性与审计

当前已补齐 lifecycle 指标和事件审计：

- 写入接受率、拒绝率、冲突率、转正率、归档率、删除率
- 候选滞留时长、冲突积压、按 memoryType 的存量分布
- 维护任务成功率
- 生命周期事件表 `b_ai_group_memory_lifecycle_event`

相关类：

- [MemoryLifecycleMetricsService.java](src/main/java/com/lx/governance/vectormemory/support/observability/MemoryLifecycleMetricsService.java)
- [MemoryLifecycleAuditService.java](src/main/java/com/lx/governance/vectormemory/support/observability/MemoryLifecycleAuditService.java)

## Lifecycle 状态模型

候选态：

- `CANDIDATE`
- `CONFLICT`
- `CONFIRMED`
- `REJECTED`

正式记忆态：

- `CONFIRMED`
- `DECAYING`
- `ARCHIVED`

分类、状态与数据库迁移边界见[生命周期说明](docs/向量记忆分类与生命周期.md)。

## 全新环境 SQL

[init_vector_memory.sql](src/main/resources/db/init_vector_memory.sql) 统一定义当前记忆、候选、冲突、审核和生命周期事件结构，含生命周期及摘要关联字段；共享死信表由 [init-ai-common.sql](../sql/init-ai-common.sql) 定义。两者均已纳入 AI 总入口，不再按 V3～V8 逐个执行。操作和验证见[数据库指南](../数据库初始化说明.md)。


## 真实 MySQL 持久化验收

整个 AI 系统按全新环境初始化，不承接旧业务数据、旧索引或旧异步任务；建库步骤见[数据库初始化说明](../数据库初始化说明.md)。

`MemoryPersistenceMySqlAcceptanceTest` 使用真实 MySQL、生产 MyBatis XML 和 Spring 事务代理，覆盖：

- 公开治理服务的归档、恢复、逻辑删除、可见性与生命周期审计。
- 摘要与原始证据关联、同范围合并后的来源/证据计数和双向审计、跨用户合并拒绝。
- 生命周期审计写入失败时，归档状态及时间整体回滚。
- 候选、冲突和审核审计 Mapper 的实际字段映射，以及治理查询返回关联的正式记忆。这一项以 Mapper 准备记录，验证持久化及查询组合，不代表完整候选转正编排验收。

仅 Redis 与向量存储边界使用替身；不启动完整应用、Nacos、MQ 或模型。使用独立合成身份，不清空表；这些测试不证明 Redis/Milvus 与 MySQL 的跨存储原子性，不替代 PoC、真实依赖联调或效果评测。

默认普通测试跳过此类。统一入口准备全新临时 MySQL 并注入 `AI_TEST_MYSQL_ENABLED=true`、`AI_TEST_MYSQL_URL`、`AI_TEST_MYSQL_USERNAME`、`AI_TEST_MYSQL_PASSWORD`。URL 仅允许 `jdbc:mysql://127.0.0.1:<端口>/governance`，不允许远端主机。准备好临时环境后，可从 `governance-suite` 根目录定向执行：

推荐先运行 `python3 ai/scripts/run_java_acceptance.py --module vector-memory-service`，自动完成上述环境准备和结果检查。手动 Maven 命令为：

```bash
TZ=UTC mvn -f ai/vector-memory-service/pom.xml -Duser.timezone=UTC \
  -Dtest=MemoryPersistenceMySqlAcceptanceTest test
```


## 完整应用启动冒烟

`VectorMemoryApplicationSmokeTest` 直接使用生产主 Application 全量扫描，通过随机端口启动真实 HTTP 服务，检查 `/actuator/health` 的整体及数据库状态为 `UP`；真实 MySQL Mapper、事务代理与内部服务全部保留。退出时检查上下文关闭、Hikari 连接池关闭、HTTP 端口可重新绑定，并在最多 5 秒内确认本轮新建的 OpenTelemetry 批处理线程退出。

自定义 Rabbit 监听器工厂通过 Spring Boot `SimpleRabbitListenerContainerFactoryConfigurer` 绑定 `spring.rabbitmq.listener.simple.*`，保留项目 JSON 消息转换器。`auto-startup=false` 必须实际阻止监听器启动，避免配置与运行行为不一致。原 YAML 的 `acknowledge-mode: manual` 曾被自定义工厂忽略；现同步改为 `auto`，与现有监听器未使用 Channel 手工确认的实现一致，保持原实际消费确认方式。启动冒烟断言真实容器采用 AUTO；不把启动验证等同于消息消费与失败重试验收。记忆生命周期和检索配置验证非默认值绑定；保留 `MilvusVectorStoreConfig` 与两个真实 VectorStore 工厂，仅替换底层 Milvus 客户端、EmbeddingModel 和 ChatModel。定时维护首次执行延后，启动测试不执行维护任务。

测试从早期启动参数加载仅控制台的日志配置，不连接业务 Logstash。测试不启用全局懒加载或循环依赖；关闭 Nacos，Redis/MQ 健康检查不纳入本轮结果，底层连接使用替身且不建立真实外部连接。数据库沿用上一节临时库环境开关，默认普通测试跳过；PoC、跨服务闭环和进程重启恢复不在本轮范围。

从 `governance-suite` 根目录运行 `python3 ai/scripts/run_java_acceptance.py --suite application-smoke --module vector-memory-service`，自动准备隔离环境并检查报告。已准备临时环境时，也可定向运行：

```bash
TZ=UTC mvn -f ai/vector-memory-service/pom.xml -Duser.timezone=UTC \
  -Dtest=VectorMemoryApplicationSmokeTest test
```
