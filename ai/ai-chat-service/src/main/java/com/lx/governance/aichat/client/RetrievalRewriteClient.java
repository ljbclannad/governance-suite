package com.lx.governance.aichat.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.RetrievalRewriteResult;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import com.lx.governance.aichat.dto.UserProfileDTO;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class RetrievalRewriteClient {
    private static final Set<String> ALLOWED_MEMORY_TYPES = Set.of("SYMPTOM", "ALLERGY", "MEDICATION", "DIET", "PREFERENCE", "OTHER");
    private static final String SYSTEM_PROMPT = """
            你是长期记忆检索查询改写器。
            你的唯一任务是把用户当前问题改写成适合向量检索的短查询。
            只输出 JSON，不要解释，不要回答用户问题，不要添加 markdown 代码块。
            优先保留主题、意图、疾病、目标、时间、禁忌、行为偏好等关键信号。
            如果原问题已经足够明确，就尽量少改写。
            JSON 字段固定为：
            {"rewrittenQuery":"单行检索 query","keywords":["关键词1","关键词2"],"filterExpression":{"operator":"AND","clauses":[{"field":"memoryType","op":"IN","values":["DIET","SYMPTOM"]},{"field":"confidenceScore","op":"GTE","values":["0.7"]},{"field":"verifiedOnly","op":"EQ","values":["false"]},{"field":"recentDays","op":"LTE","values":["90"]}],"expressions":[{"operator":"OR","clauses":[{"field":"memoryKey","op":"CONTAINS","values":["晚饭"]},{"field":"memoryContent","op":"CONTAINS","values":["控糖"]}]}]},"suggestedMemoryTypes":["DIET","SYMPTOM"],"suggestedMinConfidence":0.7,"suggestedVerifiedOnly":false,"suggestedRecentDays":90,"contextDependent":true}
            """;

    private final ChatModel chatModel;
    private final ContextBudgetProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public String rewrite(String message, SessionContext ctx, UserProfileDTO profile, String baselineQuery) {
        return rewriteStructured(message, ctx, profile, baselineQuery).getRewrittenQuery();
    }

    public RetrievalRewriteResult rewriteStructured(String message, SessionContext ctx, UserProfileDTO profile, String baseline) {
        try {
            var cfg = properties.getMemory().getRewrite();
            Prompt prompt = new Prompt(List.of(new SystemMessage(SYSTEM_PROMPT), new UserMessage(buildUserPrompt(message, ctx, profile, baseline))),
                    OpenAiChatOptions.builder().withTemperature(cfg.getTemperature()).withMaxTokens(cfg.getMaxTokens()).build());
            return parseResult(chatModel.call(prompt).getResult().getOutput().getContent());
        } catch (Exception e) {
            log.warn("LLM retrieval rewrite failed, falling back to rule-based query", e);
            return RetrievalRewriteResult.builder().rewrittenQuery("").rawResponse("").build();
        }
    }

    private String buildUserPrompt(String msg, SessionContext ctx, UserProfileDTO profile, String baseline) {
        StringBuilder p = new StringBuilder().append("原始用户问题: ").append(Objects.toString(msg, "")).append("\n")
                .append("规则版检索 query: ").append(Objects.toString(baseline, "")).append("\n");
        if (ctx != null) {
            List<String> sums = new ArrayList<>();
            if (ctx.getRecentSummaries() != null) {
                var list = ctx.getRecentSummaries();
                for (int i = Math.max(0, list.size() - 2); i < list.size(); i++) {
                    MessageSummary s = list.get(i);
                    if (s != null && s.getUserMessage() != null && !s.getUserMessage().isBlank()) sums.add(s.getUserMessage().trim());
                }
            }
            p.append("当前话题: ").append(Objects.toString(ctx.getCurrentTopic(), "")).append("\n")
                    .append("用户意图: ").append(Objects.toString(ctx.getUserIntent(), "")).append("\n")
                    .append("最近摘要: ").append(String.join("；", sums)).append("\n");
        }
        List<String> prof = new ArrayList<>();
        if (profile != null) {
            appendMapValues(prof, profile.getHealthProfile(), "goal", "goals", "disease", "chronicDisease", "chronicDiseases");
            appendMapValues(prof, profile.getBehaviorPreferences(), "dietPreference", "dietaryPreferences", "exerciseFrequency", "exerciseHabits");
        }
        return p.append("核心画像: ").append(String.join("；", prof)).append("\n")
                .append("输出要求: 返回 JSON；rewrittenQuery 长度不超过 ").append(properties.getMemory().getRewrite().getMaxQueryLength())
                .append(" 个字符；keywords 不超过 5 个；filterExpression 优先输出； filterExpression 支持 AND/OR 嵌套；field 只能是 memoryType/memoryKey/memoryContent/sourceMessage/confidenceScore/verifiedOnly/recentDays； 当 field=memoryType 时，值只能从 ")
                .append(ALLOWED_MEMORY_TYPES).append(" 中选择；op 只能是 EQ/IN/GTE/LTE/CONTAINS；suggestedMinConfidence 在 0 到 1 之间；suggestedVerifiedOnly 只能是 true/false")
                .toString();
    }

    private static void appendMapValues(List<String> out, Map<String, Object> src, String... keys) {
        if (src == null) return;
        for (String k : keys) {
            Object v = src.get(k);
            if (v instanceof List<?> list) { if (!list.isEmpty()) out.add(k + ":" + list); }
            else if (v != null) out.add(k + ":" + v);
        }
    }

    private RetrievalRewriteResult parseResult(String content) {
        String sanitized = sanitize(content);
        if (sanitized.isEmpty()) return RetrievalRewriteResult.builder().rewrittenQuery("").rawResponse("").build();
        try {
            int s = sanitized.indexOf('{'), e = sanitized.lastIndexOf('}');
            JsonNode node = objectMapper.readTree((s >= 0 && e > s) ? sanitized.substring(s, e + 1) : sanitized);
            Set<String> types = new LinkedHashSet<>();
            for (String item : readStrings(node.path("suggestedMemoryTypes"), Integer.MAX_VALUE)) {
                if (ALLOWED_MEMORY_TYPES.contains(item.toUpperCase())) types.add(item.toUpperCase());
            }
            return RetrievalRewriteResult.builder().rewrittenQuery(sanitize(node.path("rewrittenQuery").asText("")))
                    .keywords(readStrings(node.path("keywords"), 5)).filterExpression(parseFilterExpression(node.path("filterExpression")))
                    .suggestedMemoryTypes(types)
                    .suggestedMinConfidence(node.hasNonNull("suggestedMinConfidence") ? node.get("suggestedMinConfidence").asDouble() : null)
                    .suggestedVerifiedOnly(node.has("suggestedVerifiedOnly") ? node.get("suggestedVerifiedOnly").asBoolean() : null)
                    .suggestedRecentDays(node.hasNonNull("suggestedRecentDays") ? node.get("suggestedRecentDays").asInt() : null)
                    .contextDependent(node.has("contextDependent") ? node.get("contextDependent").asBoolean() : null)
                    .rawResponse(sanitized).build();
        } catch (Exception e) {
            log.debug("Failed to parse rewrite JSON, fallback to plain query", e);
            return RetrievalRewriteResult.builder().rewrittenQuery(sanitized).rawResponse(sanitized).build();
        }
    }

    private static String sanitize(String c) {
        return c == null ? "" : c.replaceAll("```json|```", " ").replaceAll("[\\r\\n]+", " ").replaceAll("^['\"`]+|['\"`]+$", "").replaceAll("\\s+", " ").trim();
    }

    private List<String> readStrings(JsonNode node, int limit) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String v = sanitize(item.asText(""));
                if (!v.isBlank()) list.add(v);
                if (list.size() >= limit) break;
            }
        }
        return list;
    }

    private StructuredMemoryQuery.FilterExpression parseFilterExpression(JsonNode node) {
        if (node == null || node.isMissingNode() || !node.isObject()) return null;
        List<StructuredMemoryQuery.FilterClause> clauses = new ArrayList<>();
        if (node.path("clauses").isArray()) {
            for (JsonNode c : node.path("clauses")) {
                String field = sanitize(c.path("field").asText("")), op = sanitize(c.path("op").asText("")).toUpperCase();
                List<String> values = readStrings(c.path("values"), Integer.MAX_VALUE);
                if (!field.isBlank() && !op.isBlank() && !values.isEmpty()) {
                    clauses.add(StructuredMemoryQuery.FilterClause.builder().field(field).op(op).values(values).build());
                }
            }
        }
        List<StructuredMemoryQuery.FilterExpression> exprs = new ArrayList<>();
        if (node.path("expressions").isArray()) {
            for (JsonNode ex : node.path("expressions")) {
                var parsed = parseFilterExpression(ex);
                if (parsed != null) exprs.add(parsed);
            }
        }
        return (clauses.isEmpty() && exprs.isEmpty()) ? null : StructuredMemoryQuery.FilterExpression.builder()
                .operator(sanitize(node.path("operator").asText("AND")).toUpperCase()).clauses(clauses).expressions(exprs).build();
    }
}
