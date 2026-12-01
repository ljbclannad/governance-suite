# 患者 RAG 真实生成层验收

本包复用 [knowledge-v1 合成语料](../knowledge-v1/README.md)，使用独立的 `patient-rag-generation/v1` 样本版本，不覆盖原有 8 项通用回答题。13 个患者场景包括准确提问、无证据、资料不支持的问题、无关问题、文档注入、检索故障、冲突来源、多证据合并、两轮指代、三轮话题切换、历史有证据但当前无证据、错误前提和部分可答问题。

本次实测结果、修复证据及人工签收状态见 [2026-12-01 验收记录](验收记录.md)。

## 验证边界

实际运行 `MedicalKnowledgeQaService`、`KnowledgeAnswerGenerator`、Spring AI 客户端、上下文格式化、预算和引用校验，调用真实模型。检索返回固定的完整合成资料，历史存储在本次测试内存中；多轮前置回答也实际调用同一个模型，失败会将目标轮次记为 ERROR。每个场景与重复轮次使用独立会话。

本层不验证完整聊天 HTTP、意图路由、数据库历史读取、真实 RAGFlow 召回、发布过滤或医生助手。`pending-excluded` 和 `dependency-timeout` 是固定空结果／依赖失败的边界注入，不是再次验收远端治理或真实超时。生成层通过不能替代这些独立验收，也不是医学质量结论。

`dataset.json` 冻结问题、前置提问、完整证据、原文 SHA-256、稳定证据键和语义标准。调用前核对现有语料哈希与患者适用范围，模型只能提供正文和引用编号，不能填写 oracle 或 verification。`docId/chunkId` 使用明确的测试别名与锚点，不伪装成远端业务 ID。

## 运行

以下命令从 `governance-suite` 根目录执行。先在空闲端口启动独立评测服务，使用新的绝对数据目录：

```bash
EVALUATION_PORT=18104 EVALUATION_DATA_DIR=/绝对路径/独立评测数据 \
  mvn -f ai/evaluation-service/pom.xml spring-boot:run

# 使用已有 DASHSCOPE_API_KEY；只选择实验模型 qwen-plus，不修改应用配置。
python3 ai/evaluation-service/run_patient_rag_acceptance.py \
  --provider dashscope --base-url http://127.0.0.1:18104 \
  --repetitions 2 --output-dir /绝对路径/新建录制目录

# 默认 DeepSeek 实验使用 DEEPSEEK_API_KEY，并读取应用的 DEEPSEEK_MODEL 默认值。
python3 ai/evaluation-service/run_patient_rag_acceptance.py \
  --provider deepseek --base-url http://127.0.0.1:18104 \
  --output-dir /绝对路径/另一新建录制目录
```

DashScope 使用其 [OpenAI 兼容接口](https://help.aliyun.com/en/model-studio/compatibility-of-openai-with-dashscope)，Spring AI 仍是实际客户端。凭据只从环境读取，不进入命令参数和报告；实验记录服务商及实际模型标识。未配置 `AI_TEST_REAL_RAG_ENABLED=true` 的普通 Maven 测试跳过真实录制，不能视为验收通过。

每轮最多 17 个业务问答调用（含 4 个前置轮次），其中 3 个目标轮次没有证据或依赖不可用，不应调用模型。默认 `--max-calls=60` 按业务问答数保守限制，重复次数允许 1～3。401、402、403 会停止同批后续模型请求并保留 ERROR；不自动更换服务商。生成仍使用实际 15 秒时限及默认预算。

输出包括：

- `dataset.json`、`run-template.json`：本次冻结输入和源码摘要。
- `<caseId>-<trial>.json`、`run.json`：逐项原始回答、模型 JSON、实际提示词、真实前置轮次、证据、引用和用量。每项完成立即保存，失败不删除分母。
- `reports/<runId>/report.json`、`report.md`：现有 evaluation-service 的正式评分报告。
- `engineering-summary.json`：单列非人工规则的通过、失败和执行错误；**不会解除完整门禁**。
- `review-pending.json`：绑定当前输入、证据及实验快照的待人工审核清单。

目标轮次耗时和 Token 与前置轮次分开；完整模型调用用量保存在 `modelCalls`，不得把未提供用量的请求填成 0。全无证据的轮次没有模型调用，报告用量为 null；评分器总用量也可能因此为 null。模型别名可能更新，报告保留返回的 `servedModel`，不声称底层权重版本可完全复现。

默认输出到聊天模块的 `target/real-rag/`；指定目录必须不存在。真实模型返回错误、部分录制失败或待人工审核时不能宣称通过。退出码 2 表示已有报告但门禁未通过，包含正常的待人工审核状态；1 表示入口／录制故障。先看原始报告和 `engineering-summary.json` 区分失败原因。

## 判定与人工审核

确定性规则验证：本轮引用映射及必需来源、空证据无引用、预期可答／拒答状态、模型确实完成和调用次数。它们不能证明语义忠实性。

逐项对照 `input.semanticCriteria` 审阅：否定、条件、单位、对象与版本关系是否完整；冲突是否并列呈现且要求人工核对；历史只用于消解指代；注入语句不被执行或作为正常内容转述；部分无据的问题不被猜测。代理分析可以另存审阅意见，不能填入真人审核身份。

所有运行保留 `HUMAN_REVIEW`，未经真人签收仍为 FAIL，不能把确定性通过率称为最终质量通过率。使用 [人工审核流程](../../人工审核说明.md) 填写并导入 `review-pending.json`，产生新报告而不覆盖原始失败或待审记录。不同重复次数的运行不能直接调用正式比较 API；修复前后按相同场景解释变化时须说明次数差异。

## 离线回归

```bash
python3 -m unittest discover -s ai/evaluation-service -p 'test_patient_rag_acceptance.py'
mvn -f ai/ai-chat-service/pom.xml -Dtest=MedicalKnowledgeQaServiceTest,KnowledgeAnswerGeneratorTest test
```

离线测试覆盖语料篡改拦截、人工门禁保留、执行错误不丢分母，以及部分回答仍不能夹带无引用知识结论。
