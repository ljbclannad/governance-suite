package com.lx.governance.aichat.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.client.DeepSeekClient;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class DeepSeekIntentAnalyzer {
    private static final String DEFAULT_TOPIC = "健康咨询";
    private static final String DEFAULT_PHASE = "consulting";
    private static final String DEFAULT_INTENT = SessionContext.UNKNOWN_INTENT;
    private static final String DEFAULT_COMPLEXITY = "simple";
    private static final Set<String> ALLOWED_INTENTS = Set.of(
            "casual_chat", "fact_query", "general_health_consultation", "profile_follow_up_answer",
            "follow_up_trend_analysis", "risk_review_request", "next_action_recommendation");
    private static final String PROMPT_HEADER = """
            你是一个专业的医疗健康对话意图分析助手。你的输出会被后续任务路由使用，因此必须优先做保守、可落地的分类，不要过度推断。如果当前信息不足，默认判定为普通咨询，而不是高风险或复杂任务。

            """;
    private static final String PROMPT_BODY = """
            请结合以下任务路由约束进行分析：
            1. 后续只会升级三类 Agent 任务：患者随访趋势分析、风险分层/人工复核、下一步随访动作建议。
            2. 如果用户只是寒暄、感谢、简单事实问答、泛化咨询、信息不足的短句，userIntent 必须保持在普通对话范围，不要拔高。
            3. 只有在出现明确趋势分析诉求（如“分析最近两周变化”）、明确风险/恶化/转人工信号、或结合上下文明确询问下一步处理建议时，才可标记为对应升级意图。
            4. 如果当前消息更像是在回答系统追问或补充资料，pendingQuestions 应帮助后续继续补全画像，不要误判为 Agent 任务。
            5. complexity 只有在涉及多指标、多时间段对比、风险判断、方案建议、需要结合历史上下文时才输出 complex，否则输出 simple。

            userIntent 只能从以下枚举中选择一个：
            - casual_chat：寒暄、感谢、礼貌回复、无明确任务目标
            - fact_query：概念解释、是什么、介绍一下、简单知识问答
            - general_health_consultation：一般健康咨询，但不足以触发 Agent 升级
            - profile_follow_up_answer：在回答系统追问、补充个人情况或画像字段
            - follow_up_trend_analysis：明确要求分析一段时间内的指标/症状/体重等变化趋势
            - risk_review_request：明确提到风险、恶化、严重、是否转人工/转医生/复核
            - next_action_recommendation：明确要求基于当前情况给出下一步处理或随访建议

            下面是 few-shot 样例，请严格参考这些边界，不要自行扩大发散：
            样例1
            当前消息：你好，在吗
            输出：{"currentTopic":"寒暄","conversationPhase":"idle","mentionedEntities":[],"extractedData":{},"userIntent":"casual_chat","pendingQuestions":[],"complexity":"simple"}

            样例2
            当前消息：糖化血红蛋白是什么意思
            输出：{"currentTopic":"糖化血红蛋白解释","conversationPhase":"consulting","mentionedEntities":["糖化血红蛋白"],"extractedData":{},"userIntent":"fact_query","pendingQuestions":[],"complexity":"simple"}

            样例3
            当前消息：我最近血糖有点高，早餐应该怎么吃
            输出：{"currentTopic":"血糖与早餐饮食","conversationPhase":"consulting","mentionedEntities":["血糖","早餐"],"extractedData":{},"userIntent":"general_health_consultation","pendingQuestions":[],"complexity":"simple"}

            样例4
            历史消息：- 最近一周体重变化怎么样
            当前消息：这周掉了1公斤
            输出：{"currentTopic":"体重变化补充","conversationPhase":"consulting","mentionedEntities":["体重"],"extractedData":{"weightChange":"1公斤"},"userIntent":"profile_follow_up_answer","pendingQuestions":[],"complexity":"simple"}

            样例5
            当前消息：帮我分析一下最近两周体重和血糖的变化趋势
            输出：{"currentTopic":"体重和血糖趋势分析","conversationPhase":"consulting","mentionedEntities":["体重","血糖"],"extractedData":{},"userIntent":"follow_up_trend_analysis","pendingQuestions":[],"complexity":"complex"}

            样例6
            当前消息：患者这几天状态恶化，需不需要转人工医生复核风险
            输出：{"currentTopic":"风险复核评估","conversationPhase":"consulting","mentionedEntities":["患者","医生","风险"],"extractedData":{},"userIntent":"risk_review_request","pendingQuestions":[],"complexity":"complex"}

            样例7
            当前消息：结合最近随访情况，下一步我该怎么做
            输出：{"currentTopic":"下一步随访建议","conversationPhase":"consulting","mentionedEntities":["随访"],"extractedData":{},"userIntent":"next_action_recommendation","pendingQuestions":[],"complexity":"complex"}

            样例8
            当前消息：最近还行
            输出：{"currentTopic":"近况反馈","conversationPhase":"consulting","mentionedEntities":[],"extractedData":{},"userIntent":"general_health_consultation","pendingQuestions":["最近主要是哪些指标或症状还行？"],"complexity":"simple"}

            请以 JSON 格式返回以下信息：
            {
              "currentTopic": "当前话题（如：血糖管理、饮食咨询）",
              "conversationPhase": "对话阶段（consulting或idle）",
              "mentionedEntities": ["提及的实体列表"],
              "extractedData": {"提取的结构化数据，如血压、体重等"},
              "userIntent": "以上枚举之一",
              "pendingQuestions": ["待确认的问题列表"],
              "complexity": "simple或complex"
            }
            额外要求：
            - 只返回 JSON，不要附加解释。
            - 不要虚构用户未提到的医学结论、检查结果或风险。
            - currentTopic 要贴近用户表达，不要写得过大过泛。
            - conversationPhase 只有在明显是闲聊时输出 idle，其余默认 consulting。
            - pendingQuestions 只保留真正缺失且会影响后续判断的关键信息，最多 3 个。
            """;

    @Autowired
    private DeepSeekClient deepSeekClient;
    @Autowired
    private AiChatMetrics metrics;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public SessionContext analyzeIntent(String currentMessage, List<MessageSummary> recentMessages) {
        return analyzeIntent(currentMessage, recentMessages, null);
    }

    public SessionContext analyzeIntentWithTimeout(String currentMessage, List<MessageSummary> recentMessages, long timeoutMs) {
        return analyzeIntent(currentMessage, recentMessages, timeoutMs);
    }

    private SessionContext analyzeIntent(String currentMessage, List<MessageSummary> recentMessages, Long timeoutMs) {
        try {
            ChatRequest req = new ChatRequest();
            req.setMessage(buildAnalysisPrompt(currentMessage, recentMessages));
            req.setCustomerId("system");
            req.setConversationId("intent-analysis-" + System.currentTimeMillis());
            ChatGenerationResult res = timeoutMs != null ? deepSeekClient.chatWithTimeout(req, timeoutMs)
                    : deepSeekClient.chat(req, null, null, Collections.emptyList());
            return parseAnalysisResult(res.getAnswer());
        } catch (Exception e) {
            log.warn("意图分析失败，本轮保留未确定意图并跳过画像补全", e);
            return createDefaultContext();
        }
    }

    private String buildAnalysisPrompt(String currentMessage, List<MessageSummary> recentMessages) {
        StringBuilder p = new StringBuilder(PROMPT_HEADER);
        if (!recentMessages.isEmpty()) {
            p.append("历史消息：\n");
            for (MessageSummary s : recentMessages) p.append("- ").append(s.getUserMessage()).append("\n");
            p.append("\n");
        }
        return p.append("当前消息：").append(currentMessage).append("\n\n").append(PROMPT_BODY).toString();
    }

    private SessionContext parseAnalysisResult(String response) {
        try {
            int start = response.indexOf('{'), end = response.lastIndexOf('}');
            String jsonStr = (start >= 0 && end > start) ? response.substring(start, end + 1) : response;
            JsonNode json = objectMapper.readTree(jsonStr);
            Map<String, Object> extracted = (json.has("extractedData") && json.get("extractedData").isObject())
                    ? objectMapper.convertValue(json.get("extractedData"), new TypeReference<Map<String, Object>>() {})
                    : new HashMap<>();
            long now = System.currentTimeMillis();
            return SessionContext.builder()
                    .currentTopic(sanitizeText(text(json, "currentTopic"), DEFAULT_TOPIC))
                    .conversationPhase("idle".equals(sanitizeText(text(json, "conversationPhase"), DEFAULT_PHASE).toLowerCase()) ? "idle" : DEFAULT_PHASE)
                    .mentionedEntities(readStringArray(json.get("mentionedEntities"), true, Integer.MAX_VALUE))
                    .extractedData(extracted)
                    .userIntent(normalizeIntent(text(json, "userIntent")))
                    .pendingQuestions(readStringArray(json.get("pendingQuestions"), false, 3))
                    .complexity("complex".equals(sanitizeText(text(json, "complexity"), DEFAULT_COMPLEXITY).toLowerCase()) ? "complex" : DEFAULT_COMPLEXITY)
                    .recentSummaries(new ArrayList<>()).sessionStartTime(now).lastUpdateTime(now).messageCount(1).build();
        } catch (Exception e) {
            log.error("解析意图分析结果失败", e);
            return createDefaultContext();
        }
    }

    private List<String> readStringArray(JsonNode node, boolean distinct, int limit) {
        if (node == null || !node.isArray()) return new ArrayList<>();
        Stream<String> s = StreamSupport.stream(node.spliterator(), false).map(JsonNode::asText)
                .filter(v -> v != null && !v.isBlank()).map(String::trim);
        if (distinct) s = s.distinct();
        return s.limit(limit).toList();
    }

    private SessionContext createDefaultContext() {
        metrics.recordIntentAnalysisFallback();
        long now = System.currentTimeMillis();
        return SessionContext.builder().currentTopic(DEFAULT_TOPIC).conversationPhase(DEFAULT_PHASE)
                .mentionedEntities(new ArrayList<>()).extractedData(new HashMap<>()).userIntent(DEFAULT_INTENT)
                .pendingQuestions(new ArrayList<>()).complexity(DEFAULT_COMPLEXITY).recentSummaries(new ArrayList<>())
                .sessionStartTime(now).lastUpdateTime(now).messageCount(1).build();
    }

    private String normalizeIntent(String rawIntent) {
        String n = sanitizeText(rawIntent, DEFAULT_INTENT).toLowerCase();
        if (ALLOWED_INTENTS.contains(n)) return n;
        metrics.recordIntentAnalysisFallback();
        log.warn("意图分析返回了未注册 intent，本轮保留未确定意图 - rawIntent: {}", rawIntent);
        return DEFAULT_INTENT;
    }

    private static String text(JsonNode node, String field) { return node.has(field) ? node.get(field).asText() : null; }
    private static String sanitizeText(String v, String fallback) { return (v == null || v.trim().isEmpty()) ? fallback : v.trim(); }
}
