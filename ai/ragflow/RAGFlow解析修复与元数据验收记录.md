# RAGFlow 解析修复与来源元数据验收记录

日期：2026-12-01。部署边界：全新系统、单实例，无旧版本/旧数据/旧异步任务兼容或迁移。

本次修复了已确认失真的 8 个表图及相关主题，补齐 Java 来源元数据链路，并修复检索上下文预算导致证据被截断的问题。真实 Java→RAGFlow 定向验收通过。**本次没有覆盖五份 PDF 的全部内容，也没有将原泛化验收的失败结论改为通过。**

## 改动与范围

1. 上传及批量 manifest 接收来源元数据：标题沿用 `title`；发布机构、版本/发布日期、原文页码/章节、内容类型、适用人群进入结构化 JSON；审核状态仍由本地治理记录决定。另保留原件文件名及 SHA-256。
2. 元数据在本地事务持久化，解析前写入本轮绑定的 RAGFlow 文档 `meta_fields`。失败不会继续解析发布，重试覆盖同一远端文档，不重复上传。远端保存上传时的来源快照，本地治理后的审核、版本/日期才是业务检索的当前依据。
3. 检索增加发布机构、章节和内容类型过滤；沿用版本、人群及日期过滤。返回 `metadata.sourceMetadata`，患者引用卡和医生工具保留来源信息；患者生成预算包含这些字段。
4. 超预算候选整段跳过，继续选择后续完整候选；全部放不下时返回可区分原因的空证据。增加显式 `diversifyDocuments` 选项，优先不同本地文档，不额外调用远端；默认关闭。本次实验没有证据表明该选项优于默认设置。
5. 修改知识库初始化 SQL 并重新生成 AI 总入口。没有旧库迁移脚本，没有服务器部署或正式启用。

完整字段约束和 API 行为见[知识库说明](../knowledge-base-service/README.md#来源元数据与校正版导入)。RAGFlow 的写入契约按[官方 1.0 HTTP API](https://ragflow.io/docs/v1.0.0/http_api_reference)核对，实际 Java PATCH 与回查也已执行。

## 原页校对

原件位于本机 `Downloads/成人体重管理资料_2026-11-30/`，本次未修改。逐页渲染查看表格列、页码、符号和流程箭头，整理为语义转写 Markdown；不是逐字复制整份指南，也没有让回答模型补写数字或流程。原件哈希及转写后的逐字符完整性检查（忽略空白）见 [text-integrity.json](../knowledge-base-service/acceptance/ragflow-source-repair-v1/text-integrity.json)。

| 原资料 | PDF 物理页码 | 修复内容 |
| --- | --- | --- |
| D2 成人肥胖食养指南（2024） | 18 | 表2.2 全部行、表头单位、鲜/干分组、食物举例及三条脚注 |
| D3 体重管理指导原则（2024） | 15 | 成年人完整流程：分类、条件、是/否分支、随诊和未达标回路 |
| D4 国家基层肥胖症综合管理技术指南（2025） | 2 | 管理团队、人员培训、基本设备及服务要求，恢复双栏顺序 |
| D4 | 4 | 表1 全部分级区间及单位、肥胖评估、继发性肥胖线索与转诊 |
| D4 | 4 | 综合管理原则、治疗阶段、评估间隔和三餐供能关系 |
| D4 | 10 | 附录4 两列全部项目：频次、强度公式、每周时长、抗阻组数及运动类型 |
| D5 中国肥胖行为与生活方式干预指南（2026） | 11 | 图1 全部主流程、治疗分支、分期目标及效果不佳回路 |
| D5 | 18 | 表14 全部研究设计、适用场景、优势和局限性 |

[manifest.json](../knowledge-base-service/acceptance/ragflow-source-repair-v1/manifest.json) 保存校正版哈希和来源元数据；`normalized/` 保存可审阅正文。D3 发布机构另据[中国疾控营养与健康所转载的发布通知](https://www.chinanutri.cn/xwzx_238/xyxw/202501/t20250106_303707.html)核对，日期仍仅记录本包已采用的年精度。

这些转写材料保留 `reviewStatus=pending`；工程核对不能代表专业内容审核。仅本轮隔离 Java 验收为验证发布链路，使用明确标记为 `isolated-engineering-check` 的审核记录，不是正式业务发布。

## 真实验证

通过 [run_source_repair_acceptance.py](../evaluation-service/run_source_repair_acceptance.py) 创建独立 MySQL 和 Java 知识库应用，由 Java 公开 API 建库、上传、解析、审核、检索。真实 RAGFlow 使用原环境的 text-embedding-v3、qwen3-rerank；未调用回答模型。候选库将每个完整主题作为一个独立 Markdown 文档，`GeneralChunker:SixApplesFall.chunk_token_size=4096` 仅对本轮新库生效，未修改项目默认值或既有库。

- 8 个文档各得到 1 个片段；校正版正文与 Java/RAGFlow 快照忽略空白后完整一致，片段为 301～868 字符。
- 本地来源元数据与 RAGFlow 回查一致；审核前返回 `NO_PUBLISHED_EVIDENCE`，不绕过本地发布限制。
- 发布机构、人群无匹配时返回 `EMPTY`；内容类型过滤返回的全部结果均为表格。
- 固定题取原预登记中的 G02、G07、G11～G15、G18、G20、X06，共 10 题；另补 3 道表格其他行/列核对题。这 3 题在校对后编制，**不是盲测泛化题**。13 题在调用前保存；目标是 Top5 是否覆盖所有必需校对主题，不能等同于回答正确率。

| 设置 | 完整主题召回 | 不可用请求 | Java HTTP 中位耗时 | 最大耗时 |
| --- | --- | --- | --- | --- |
| 混合检索，不重排 | 13/13 | 0/13 | 286 ms | 314 ms |
| 混合检索，qwen3-rerank | 13/13 | 0/13 | 419 ms | 565 ms |
| 重排并开启文档多样性 | 13/13 | 0/13 | 416 ms | 470 ms |

合计 39 次请求。[冻结问题](../knowledge-base-service/acceptance/ragflow-source-repair-v1/cases.json)、[逐次观测](../knowledge-base-service/acceptance/ragflow-source-repair-v1/observations.json)、[过滤验证](../knowledge-base-service/acceptance/ragflow-source-repair-v1/filters.json)、[汇总](../knowledge-base-service/acceptance/ragflow-source-repair-v1/summary.json)均保留。这是 8 个主题的小规模串行测量，不能作为并发 SLA，不能与原五资料 58 题的总体指标直接做百分比提升比较。

## 自动化检查

工作目录为 `governance-suite`：

```bash
mvn -q -f ai/knowledge-base-service/pom.xml test
mvn -q -f ai/ai-chat-service/pom.xml -Dtest=MedicalKnowledgeQaServiceTest test
mvn -q -f ai/doctor-assistant-agent/pom.xml -Dtest=HealthKnowledgeServiceTest,ToolRegistryTest test
python3 ai/scripts/generate_init.py --check
python3 ai/evaluation-service/run_source_repair_acceptance.py --output-dir /tmp/ragflow-metadata-repair-20261201/java-acceptance-2
```

知识库 124 项执行通过、5 项依赖环境的测试跳过（完整应用冒烟 1 项、MySQL 专项 4 项）；患者回答 12 项、医生知识/工具 13 项通过，共 149 项 Java 测试执行通过。SQL 总入口与 6 份维护源一致，且本次真实链路另行在全新 MySQL 上初始化并完成入库。回归覆盖非法元数据、重复上传冲突、元数据同步超时重试不重复上传、元数据过滤、源头撤销保护、完整片段预算、引用来源和 Token 预算。

本次没有重跑患者到真实回答模型的完整链路；患者和医生侧元数据透传通过定向测试验证。既有模型验收结果不自动延伸为本批校正版的回答忠实性结论。

## 资源与后续边界

完成验收的本地 `kbId=kb_98f851cd33854f67b921566a72c88d30`，远端 dataset `5cebd931c9b942f7943e5fb921b572df`。首轮脚本审核路径写错而停止，远端 dataset `f9f6aa32d8f34d5a8915717b3709e9cb` 的 8 份资料未在本地审核；脚本修正后在新库完成。两批资源均保留，记录见[资源清单](../knowledge-base-service/acceptance/ragflow-source-repair-v1/retained-resources.json)，未删除远端资料。本轮 Java/MySQL 进程已退出。

原 PoC `8110ca31b8304d6084c50d02ad41587e` 和原泛化候选 `5f6ccefa07374a62a0d4f842a3580121` 未修改。后续应将校正版经审核纳入完整候选语料，处理被替代的失真切片，按同一五资料 58 题复测；不能把正确转写与错误 OCR 并列发布后就视为修复完成。跨文档召回补全、未校对章节、完整回答忠实性及专业审核仍需独立验收。
