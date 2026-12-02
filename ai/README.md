# AI 服务体系

以患者对话为入口，结合画像、分层记忆、医疗知识检索、医生助手任务和人工复核，并提供独立评测服务。业务服务使用 Java 17 与 Spring Boot，独立评测服务使用 Python；Java 依赖版本以[根 pom.xml](../pom.xml)及各模块 POM 为准。

## 部署与验收范围

整个 AI 系统按全新建设交付，不承接旧业务版本、历史数据、旧索引或旧异步任务。数据库按[全新环境初始化](数据库初始化说明.md#新环境初始化)，不安排旧版本兼容或存量迁移；已有 PoC 资料不构成存量业务前提。新系统运行后的重复提交、任务重试和进程重启恢复仍需保障，详见[建设前提](AGENTS.md#建设前提整个-ai-系统全新建设)。

本项目采用单实例部署：同一环境中，每个 AI 服务仅运行一个应用进程，服务之间继续通过 HTTP、RabbitMQ 等协作。开发与验收遵循[单实例规范](AGENTS.md#部署范围单实例)。并发、重试、审批事务、依赖故障和重启恢复属于本项目范围。

## 模块地图

| 模块 | 默认端口 | 职责与说明 |
| --- | --- | --- |
| [ai-chat-service](ai-chat-service/README.md) | 8100 | 患者入口、上下文、历史与路由编排 |
| user-profile-service | 8101 | 用户画像、候选字段与冲突治理 |
| [vector-memory-service](vector-memory-service/README.md) | 8102 | 长期记忆抽取、检索与生命周期治理 |
| [knowledge-base-service](knowledge-base-service/README.md) | 8103 | RAGFlow 接入、知识导入、受管发布、检索与来源治理 |
| [doctor-assistant-agent](doctor-assistant-agent/README.md) | 8088 | 任务分析、结构化结果与人工复核 |
| [evaluation-service](evaluation-service/README.md) | 8104 | 样本版本、确定性评分、报告与版本对比 |
| [agent-platform-common](agent-platform-common/README.md) | 无 | 两个入口服务共用的平台协议与运行时 JAR |

## 主链路

患者消息进入聊天服务后，根据条件进入普通对话、知识问答或医生助手任务。画像与长期记忆按需加载。医生助手返回 `patientSafeReply`、`structuredResult` 和 `doctorWorkbenchPayload`；患者端只消费安全回复及患者可见证据。

知识问答由聊天服务结合多轮上下文，经知识库服务调用 RAGFlow 检索，再由 Java 侧模型综合多条证据生成回答、校验引用并返回来源。无证据时拒答，检索或生成失败时明确降级；同步和 SSE 共用该流程，SSE 发布校验后的完整回答。RAGFlow 负责解析、索引、召回及相关性重排，知识库服务负责身份、审核、修订与发布控制；长期记忆的 Milvus 链路独立保留。接口和预算见[患者 RAG 知识问答](ai-chat-service/README.md#ragflow-知识问答)。

高风险随访试点和复核进度查询有独立处理路径。Agent 失败是否回退普通对话受配置控制，不能把失败视为已创建复核任务。完整顺序、短路与异常分支见[整合时序](智能对话与医生助手整合时序图.md)。

## 快速开始

以下命令从 `governance-suite` 根目录执行。先按[本地运行与排障](本地运行与排障.md)准备基础设施、数据库与环境变量，再启动：

```bash
bash sh/run/start-ai-services.sh --all
```

聊天工作台地址为 `http://localhost:8100/`；停止整套服务使用 `bash sh/run/stop-ai-services.sh --all`。默认中间件可能指向远端环境，启动前按运行指南确认隔离配置。

`--all` 包含知识库与评测在内的六个可部署服务，公共 JAR 不单独启动。启动脚本检查 `DASHSCOPE_API_KEY` 和 `DEEPSEEK_API_KEY`；知识问答还需准备 RAGFlow 地址、凭据及模型配置，并为知识库、聊天和医生助手注入一致的 `KB_SERVICE_TOKEN`，详见[RAGFlow 配置](本地运行与排障.md#ragflow-知识库配置)。

## 基础设施依赖

中间件连接、环境隔离和凭据准备集中在[运行指南](本地运行与排障.md#基础设施依赖)。此入口保留供仓库首页链接使用。

## 文档导航

| 需要完成的事 | 阅读入口 |
| --- | --- |
| 修改模块、确定验证范围 | [协作规范](AGENTS.md) |
| 理解请求如何流转 | [整合时序](智能对话与医生助手整合时序图.md) |
| 使用患者聊天、了解幂等与预算 | [聊天服务说明](ai-chat-service/README.md) |
| 配置环境、启动、调试和排障 | [本地运行与排障](本地运行与排障.md) |
| 初始化全新数据库 | [数据库初始化说明](数据库初始化说明.md) |
| 导入知识、维护来源元数据及批量预检 | [知识库来源元数据与校正版导入](knowledge-base-service/README.md#来源元数据与校正版导入) |
| 了解 RAGFlow 接入与质量实验 | [RAGFlow 文档目录](ragflow/README.md)、[解析修复与元数据验收](ragflow/RAGFlow解析修复与元数据验收记录.md) |
| 验证患者 RAG 真实回答与完整链路 | [真实生成层验收](evaluation-service/acceptance/patient-rag-v1/README.md)、[完整链路验收](evaluation-service/acceptance/patient-rag-chain-v1/README.md) |
| 录入并校验人工审核结论 | [人工审核说明](evaluation-service/人工审核说明.md) |
| 演示患者登记与医生审批 | [高风险随访演示](高风险随访演示.md) |
| 选择测试及了解验收边界 | [测试分层](人工智能服务测试分层.md) |
| 采集真实调用并参与评测 | [真实调用采集](真实调用采集说明.md) |
| 学习设计取舍与评估方法 | [学习与设计参考](学习与设计参考.md) |

## 高风险随访提醒试点

试点默认关闭。启用条件、服务间认证和审批投递契约见[医生助手说明](doctor-assistant-agent/README.md#高风险随访提醒)，双角色操作见[随访演示](高风险随访演示.md)。

## 患者聊天入口与会话归属

身份校验、匿名 Cookie、工作台交互与历史访问说明已集中到[聊天服务说明](ai-chat-service/README.md#患者聊天入口与会话归属)；会话归属与持久化结构随[新环境初始化](数据库初始化说明.md#新环境初始化)创建。

## 固定业务回归

[固定回归](evaluation-service/regression/README.md)覆盖路由、幂等、依赖失败与现有审批能力。报告区分已执行测试与尚未覆盖范围，离线测试通过不能替代真实模型质量或完整环境联调。

RAGFlow 接入方案、接口验收、解析与检索实验及成人体重管理资料入库记录集中在 [RAGFlow 文档目录](ragflow/README.md)。数据库与 Java 核心验收工具见 [scripts](scripts/README.md)。质量与正式启用仍以专题验收记录为准。

## RAG 当前实现与验收边界

来源元数据已贯通上传、远端同步、检索和患者／医生引用。知识库进一步统一了不可变来源快照与当前治理视图、人群归一化和标签长度校验；批量导入逐条隔离错误，预检与实际导入共用校验并返回条目序号及错误码。行为与限制以[知识库说明](knowledge-base-service/README.md#来源元数据与校正版导入)为准。

患者聊天 → Java 知识库 → 真实 RAGFlow → DashScope `qwen-plus` 的隔离链路已完成定向验收，覆盖多轮上下文、来源引用、无证据拒答与 SSE。该实验没有改变默认 DeepSeek 配置；Redis／ES 使用边界替身，人工签收仍待完成，见[完整链路记录](evaluation-service/acceptance/patient-rag-chain-v1/验收记录.md)。

解析校正版的 8 个主题已完成 13 题、39 次真实检索定向验证，但不代表五份 PDF 的全部内容或原 58 题泛化集已通过。校正版纳入完整候选语料后的全量复测、跨文档证据完整性、真实资料回答忠实性及医学专业审核仍需验收，见[解析修复与元数据记录](ragflow/RAGFlow解析修复与元数据验收记录.md)。工程实现与局部验收通过不等于正式启用通过。
