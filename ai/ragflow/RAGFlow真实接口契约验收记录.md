# RAGFlow 真实接口契约验收记录

2026-12-01 后续清理：按用户明确要求，本次 PoC 专用 Python 工具及配套测试已删除。本文保留当时的实验方法、已执行结果和原始证据，不再提供可直接运行的 PoC 入口；历史通过数量不代表当前仍保留同名测试。数据库与 Java 核心验收继续保留，见 [数据库与 Java 验收工具说明](../scripts/README.md)。

日期：2026-12-01（Asia/Shanghai）。范围：Java `knowledge-base-service` → 实际部署 RAGFlow。仅使用本次新建隔离库和合成文本；没有修改既有 PoC、全局模型、服务器配置或已部署 Java 服务，没有删除资源。

## 结论

最终代码在全新隔离环境完成 **36 项检查**：建库、上传、解析轮询、文档分页、300 条片段跨页同步、审核发布、普通／重排检索、来源与修订校验及撤销全部通过。Java 与本次 MySQL 均正常关闭。

本次发现并修复两个问题：实际解析字段及状态枚举不匹配；嵌套 Spring Map 绑定改写解析配置键和数组。此结论仅证明接口及治理链路，不代表医学质量、检索效果、PDF 解析质量或性能门禁通过。

## 实际环境与凭据

- SSH 别名：`127`；服务器 RAGFlow 仅绑定 `127.0.0.1:9390`，本机通过 SSH 隧道访问 `http://127.0.0.1:9390`。
- 运行版本：容器 `VERSION` 为 `v1.0.0`。
- 镜像：`swr.cn-north-4.myhuaweicloud.com/infiniflow/ragflow:v1.0.0`。
- 运行镜像与部署锁定摘要一致：`sha256:ed8dff41a7530ed8fb037fe7479a7c535429d42fa8d00aec28b54bcbc056934d`。
- 业务模型实例：`governance-dashscope`，厂商 `Tongyi-Qianwen`；两项模型均为 active，已用实际建库／检索验证。

| 用途 | 完整名称 | 本轮使用的模型 ID |
| --- | --- | --- |
| Embedding | `text-embedding-v3@governance-dashscope@Tongyi-Qianwen`（dataset 接口回显） | `f45889b3c85b4ae6afbb1565fde730c9` |
| 重排 | `qwen3-rerank` / `governance-dashscope` / `Tongyi-Qianwen` | `3d94dcf267334215a6a2c802b4831a2c` |

开始时本机没有 RAGFlow 凭据，部署中的 API Token 数为 0。用户在业务账号创建 API Key 并保存本机私有文件后，按用户要求将唯一赋值加入 `~/.zshrc`；独立 `zsh` 加载检查通过。验收脚本只读取 `export RAGFLOW_API_KEY=` 单行字面赋值，不执行配置中的其他代码。密钥仅通过 Java 子进程环境注入，未写入源码、报告、命令参数或本记录。

Java 使用临时随机服务凭据，与 RAGFlow API Key 分开；MySQL 9.2.0 使用本机新数据目录、随机端口及临时测试账户。Nacos、Redis 健康探测及外部追踪关闭，真实 worker 开启；检索超时仍为 2 秒，离线 HTTP 为 30 秒。

## 最终隔离资源及映射

| 身份 | 值 |
| --- | --- |
| 本地 kbId | `kb_638b6b8386d1468c83c6af713302163f` |
| RAGFlow dataset ID | `61e9f2ab86b64dfab11fc01c1be731a2` |
| 大文本本地 docId | `doc_41fca08143c02d787dcb1790a6a803a6` |
| 大文本远端文档 ID | `14b61146d9004ce48b011b5bd13b7bd5` |
| 小文本本地 docId | `doc_3c70aed9cda28d3c77f9d1a6078b5841` |
| 小文本远端文档 ID | `e2bc3980b3534af689d5a8b0e485f70a` |

两份资料分别为 300 条和 1 条片段，`revision=indexRevision=1`。最终大文本已在本地治理层失效，小文本保持待审核；业务检索无已发布证据。远端文档和索引仍保留，不能以远端完成解析替代本地发布许可。

资料均由脚本生成，含明确的“合成资料／非医疗建议”说明。原件 SHA256：

- 大文本：`b60138f57ec88ab49e5d8e16c41519fe33852d1f0236bdb770ad9a3fb576ffe3`。
- 小文本：`c1c2aba06c413a60af8ad5193bb771e7458fc25979bf0edef6305762a8e61bd6`。

最终 dataset 的 `GeneralChunker:SixApplesFall` 回显 `chunk_token_size=128`、`delimiters=["\n"]`、`overlapped_percent=0`、`enable_children=false`，与请求一致；未修改已有 dataset。语言采用远端默认 English，本轮没有 PDF、表格或语言配置质量验收。

## 真实接口结果

| 验证项 | 结果 |
| --- | --- |
| 正确凭据／无匹配 dataset 查询 | HTTP 200，业务码 0，空数组 |
| `page_size=101` 非法分页 | HTTP 200，业务码 101；不能仅看 HTTP 判成功 |
| 错误凭据 | HTTP 401，业务码 401 |
| Java 建库／重复相同 requestKey | 相同本地 kbId；远端唯一 dataset，最终绑定 READY |
| Java 上传／重复相同内容 | 每份资料复用本地 docId；远端共两份文档 |
| 异步解析与轮询 | 实际响应使用 `ingestion_status`；完成值为 `COMPLETED` |
| 文档分页 | `page_size=1` 取得两页及终止页，total=2，无重复 ID |
| 片段分页 | Java 每页 100 条，完整同步 300 条；另以 page_size=1 验证前两页不同 |
| 本地映射 | 原件哈希、片段数量、解析记录、文档修订与索引修订一致 |
| 审核前 | `NO_PUBLISHED_EVIDENCE`，返回 0 条证据 |
| 审核后，不重排 | `HIT`；证据对应本地文档、片段正文、修订与来源 |
| 审核后，开启重排 | `HIT`；调用实际 qwen3-rerank，分数类型为 `ragflow_reranked_with_medical_rules` |
| 失效后重复同一问题 | `NO_PUBLISHED_EVIDENCE`，返回 0 条证据 |
| 同步任务 | 建库与两次导入共 3 个任务，全部 DONE |

TXT 没有 PDF 页码，`positions` 为 null；没有伪造页码。测试查询关闭改写，开启混合检索，`topK=3`、`similarityThreshold=0`，用于检验接口及治理行为，不用于评判相关性或确定正式阈值。

## 本轮延迟记录

以下为最终全新环境单次观测，包含本机 Java、SSH 隧道和实际依赖。解析计时从上传 HTTP 完成后的等待开始，含远端处理、轮询与本地同步；不等于纯模型耗时。

| 操作 | 实测 |
| --- | --- |
| 建库后等待 READY | 2.038 秒 |
| 大文本上传后等待 300 条片段就绪 | 25.615 秒 |
| 小文本上传后等待就绪 | 6.112 秒 |
| 审核前 Java 搜索 | 15.70 毫秒 |
| 审核后普通 Java 搜索 | 398.67 毫秒 |
| 审核后重排 Java 搜索 | 631.67 毫秒 |
| 失效后 Java 搜索 | 3.79 毫秒 |

没有计算 P50/P95、吞吐或冷启动分布，不宣称性能达标。

## 缺陷复现与修复

### 解析状态协议

首轮真实上传成功后，Java 读取不存在的 `run`，进入 `UPLOADED/ATTENTION` 并报告 `UNKNOWN_PARSE_STATUS`。响应实际为 `ingestion_status=UNSTART`。进一步解析返回 `COMPLETED`，并非先前替身中的 `DONE`。

读取实际部署前端的状态枚举后，worker 改为：`UNSTART` 提交；`CREATED/SCHEDULED/RUNNING/STOPPING` 继续等待且不重复解析；`COMPLETED` 同步完整快照；`FAILED/STOPPED` 明确失败；未知值保守拒绝。同步更新 HTTP 替身，并覆盖正常流转、结果不确定的重试核对、排队、失败、停止及缺失状态。修复前新增回归实际失败于 `UNKNOWN_PARSE_STATUS`，修复后通过。

第二轮中已在远端完成的文档，通过同一隔离 MySQL、原件和公开普通 retry 恢复，同一本地／远端身份同步 300 条片段；没有重建该库、重复上传或直接改任务表。后续又从全新环境验证最终代码。

### 解析配置结构

最初直接嵌套 Map 配置未保持组件键；补方括号后，数组仍被 Spring 绑定为 `{"0":"\n"}`。真实 dataset 回显先后出现默认 512-token 配置和非数组分隔符，说明仅检查 Java 配置字符串不足以证明远端配置正确。

将配置改为 `knowledge-base.ragflow.parser-config-json`／`RAGFLOW_PARSER_CONFIG_JSON`，作为 JSON 字符串校验后原样发送。非对象或无效 JSON 在任何远端写入前报 `INVALID_PARSER_CONFIGURATION`，不进入结果不确定阶段。测试覆盖 Spring 绑定、实际 HTTP 请求体及错误配置拒绝；最终真实 dataset 回显键、数值、布尔及数组全部一致。不为新系统保留旧 Map 配置兼容分支。

## 复现入口与证据

以下保留当时的连接方式和证据位置；PoC 编排工具已删除。

先在独立终端保持 SSH 隧道运行（服务器别名来自本机 SSH 配置）：

```bash
ssh -N -o StrictHostKeyChecking=yes -o ConnectTimeout=8 -o ExitOnForwardFailure=yes \
  -L 127.0.0.1:9390:127.0.0.1:9390 127
```

当时还运行了独立真实验收入口（现已删除）：

> 历史 PoC 执行命令已移除，相关工具已按用户要求删除；当时的结果和证据继续保留。

已删除的验收入口当时会创建新的隔离资源。当前保留的验收方式见[知识库 README](../knowledge-base-service/README.md#真实-ragflow-接口契约验收)。

本机原始证据保留目录：

- 最终全新通过：`/var/folders/79/pxmq9t4178b4lzkxm9hhdxb40000gn/T/ai-java-acceptance-jg25ain9`。
- 状态修复与普通 retry：`/var/folders/79/pxmq9t4178b4lzkxm9hhdxb40000gn/T/ai-java-acceptance-lwlp2tp2`。
- 首轮问题复现：`/var/folders/79/pxmq9t4178b4lzkxm9hhdxb40000gn/T/ai-java-acceptance-ioz2t9rg`。

各目录的 `real-ragflow-summary.json` 记录请求状态与耗时、映射、配置和检查结果；`document-*-chunks.json` 记录合成快照，`originals/` 保留原件。中间通过记录早于解析配置完整修复，不能替代最终报告。私有数据库账户文件不属于交付材料，不复制其内容。

保留的远端测试资源（共 3 个 dataset、5 份合成文档）：

| 轮次 | 本地 kbId | 远端 dataset ID | 文档数与状态 |
| --- | --- | --- | --- |
| 首轮复现 | `kb_5e9db8bafcf448378d04e4824b6b4f3e` | `375af2a8d9af4051b4727b74dd1982dd` | 1，未解析／本地待处理 |
| 修复恢复 | `kb_461ff70576be4d5798d25df09cdb0cdd` | `645754deda414a5698fd6ccdaa48b109` | 2，已解析；本地大文本失效、小文本待审核 |
| 最终复验 | `kb_638b6b8386d1468c83c6af713302163f` | `61e9f2ab86b64dfab11fc01c1be731a2` | 2，已解析；本地大文本失效、小文本待审核 |

未执行清理；删除远端库、原件或本地数据库须另行取得授权。

## 回归验证与未验证项

```bash
mvn -q -f ai/knowledge-base-service/pom.xml \
  -Dtest=RagflowLifecycleTest,RagflowClientTest,RagflowParserConfigurationTest,RagflowCrashFixtureTest test
python3 ai/scripts/run_java_acceptance.py --module knowledge-base-service
python3 ai/scripts/run_java_acceptance.py --suite knowledge-recovery
# 以下命令在 governance-suite/ai 下执行
python3 -m unittest discover -s sql -p 'test_*.py'
```

定向 Java 共 35 项通过，失败、错误、跳过均为 0；真实 MySQL 持久化 4 项通过；Python 编排及凭据处理 12 项通过。进程强停恢复 4 个场景通过，远端建库／上传／解析各 1 次，第四项经普通 retry 完成；此层远端仍为替身，不能算真实 RAGFlow 故障验收。其原始报告位于 `/var/folders/79/pxmq9t4178b4lzkxm9hhdxb40000gn/T/ai-java-acceptance-fxrn5g4l`。本轮日志及交付报告未检出 API Key，文档链接目标检查通过。

未执行：真实 RAGFlow 服务强停／重启、远端数据库故障、PDF／表格解析抽检、Recall/MRR、固定问题集重排 A/B、冷启动与负载性能、患者和医生完整业务会话的真实模型端到端验收、正式业务库启用。此前替身恢复与跨服务验收不替代这些项目。
