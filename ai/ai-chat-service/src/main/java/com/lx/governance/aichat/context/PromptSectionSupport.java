package com.lx.governance.aichat.context;

import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.ConversationMessage;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.UserProfileDTO;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class PromptSectionSupport {
    private final ContextBudgetProperties properties;
    private final ConversationHistoryManager conversationHistoryManager;

    public String buildConversationHistory(String customerId, String conversationId, int budget) {
        try {
            List<ConversationMessage> history = conversationHistoryManager.getRecentHistory(
                    customerId, conversationId, properties.getConversation().getMaxRounds());
            return history.isEmpty() ? "" : conversationHistoryManager.formatHistory(history, budget);
        } catch (Exception e) {
            log.error("构建对话历史失败", e);
            return "";
        }
    }

    public String formatSessionContext(SessionContext ctx) {
        if (ctx == null) return "";
        StringBuilder sb = new StringBuilder();
        if (ctx.getCurrentTopic() != null) sb.append("当前话题：").append(ctx.getCurrentTopic()).append("\n");
        if (ctx.getConversationPhase() != null) sb.append("对话阶段：").append(ctx.getConversationPhase()).append("\n");
        if (ctx.getUserIntent() != null) sb.append("用户意图：").append(ctx.getUserIntent()).append("\n");
        if (ctx.getRecentSummaries() != null && !ctx.getRecentSummaries().isEmpty()) {
            sb.append("最近对话：\n");
            for (MessageSummary s : ctx.getRecentSummaries()) {
                if (s.getUserMessage() != null) sb.append("  - ").append(s.getUserMessage()).append("\n");
            }
        }
        if (ctx.getMentionedEntities() != null && !ctx.getMentionedEntities().isEmpty()) {
            sb.append("提及实体：").append(String.join("、", ctx.getMentionedEntities())).append("\n");
        }
        return sb.toString();
    }

    public String buildPrioritizedSessionContext(SessionContext ctx, int budget) {
        if (ctx == null || budget <= 0) return "";
        StringBuilder sb = new StringBuilder();
        AtomicInteger used = new AtomicInteger();
        appendLineWithBudget(sb, "当前话题：", ctx.getCurrentTopic(), budget, used, false);
        appendLineWithBudget(sb, "用户意图：", ctx.getUserIntent(), budget, used, false);
        appendLineWithBudget(sb, "对话阶段：", ctx.getConversationPhase(), budget, used, false);
        appendListWithBudget(sb, "待确认问题", ctx.getPendingQuestions(), budget, used, 2);
        appendListWithBudget(sb, "提及实体", ctx.getMentionedEntities(), budget, used, 6);
        if (ctx.getExtractedData() != null && !ctx.getExtractedData().isEmpty() && used.get() < budget) {
            String joined = ctx.getExtractedData().entrySet().stream().filter(e -> e.getKey() != null && e.getValue() != null)
                    .limit(3).map(e -> e.getKey() + "=" + e.getValue()).reduce((l, r) -> l + "；" + r).orElse("");
            appendLineWithBudget(sb, "已提取数据：", joined, budget, used, true);
        }
        appendRecentSummariesWithBudget(sb, ctx.getRecentSummaries(), budget, used, 2);
        return sb.toString();
    }

    public String extractCoreProfile(UserProfileDTO profile) {
        if (profile == null) return "";
        StringBuilder core = new StringBuilder();
        Map<String, Object> basic = profile.getBasicInfo(), health = profile.getHealthProfile();
        appendField(core, basic, "name", "姓名：", "");
        appendField(core, basic, "age", "年龄：", "岁");
        appendField(core, basic, "gender", "性别：", "");
        appendField(core, health, "bloodPressure", "血压：", "");
        appendField(core, health, "bmi", "BMI：", "");
        appendField(core, health, "bloodSugar", "血糖：", "");
        appendListField(core, health, "allergies", "过敏：");
        appendListField(core, health, "goals", "健康目标：");
        return core.toString();
    }

    public String extractExtendedProfile(UserProfileDTO profile, String question, int budget) {
        if (profile == null) return "";
        StringBuilder line = new StringBuilder();
        String q = question == null ? "" : question.toLowerCase();
        if (containsAny(q, "饮食", "吃", "食物", "营养", "餐")) appendListField(line, profile.getBehaviorPreferences(), "dietaryPreferences", "饮食偏好：");
        else if (containsAny(q, "运动", "锻炼", "健身", "瑜伽", "跑步")) appendListField(line, profile.getBehaviorPreferences(), "exerciseHabits", "运动习惯：");
        else if (containsAny(q, "药", "治疗", "疾病")) appendListField(line, profile.getHealthProfile(), "chronicDiseases", "慢性病：");
        else appendField(line, profile.getHealthProfile(), "lastAssessmentDate", "最近评估：", "");
        String text = line.toString();
        return !text.isEmpty() && estimateTokens(text) <= budget ? text : "";
    }

    public String selectRelevantMemories(List<MemoryItemDTO> memories, int budget) {
        if (memories == null || memories.isEmpty()) return "";
        StringBuilder selected = new StringBuilder();
        int used = 0;
        double threshold = properties.getMemory().getSimilarityThreshold();
        for (MemoryItemDTO m : memories) {
            if (m.getSimilarity() == null || m.getSimilarity() < threshold) continue;
            String text = String.format("- %s (相关度: %.0f%%)\n", m.getContent(), m.getSimilarity() * 100);
            int tokens = estimateTokens(text);
            if (used + tokens > budget) break;
            selected.append(text);
            used += tokens;
        }
        return selected.toString();
    }

    public String formatShortTermMemories(List<String> memories, int budget) {
        if (memories == null || memories.isEmpty() || budget <= 0) return "";
        StringBuilder selected = new StringBuilder();
        int used = 0;
        for (String m : memories) {
            String line = "- " + m + "\n";
            int tokens = estimateTokens(line);
            if (used + tokens > budget) break;
            selected.append(line);
            used += tokens;
        }
        return selected.toString();
    }

    public int estimateTokens(String text) { return PromptTokenBudget.estimate(text); }

    public String compressText(String text, int targetBudget) {
        int estimated = estimateTokens(text);
        if (estimated <= targetBudget) return text;
        int len = (int) (text.length() * ((double) targetBudget / estimated) * 0.9);
        return len >= text.length() ? text : text.substring(0, len) + "...";
    }

    private static boolean containsAny(String q, String... keys) {
        for (String k : keys) if (q.contains(k)) return true;
        return false;
    }

    private void appendField(StringBuilder sb, Map<String, Object> map, String key, String label, String suffix) {
        if (map != null && map.containsKey(key)) sb.append(label).append(map.get(key)).append(suffix).append("\n");
    }

    @SuppressWarnings("unchecked")
    private void appendListField(StringBuilder sb, Map<String, Object> map, String key, String label) {
        if (map != null && map.get(key) instanceof List<?> raw && !raw.isEmpty()) {
            sb.append(label).append(String.join("、", (List<String>) raw)).append("\n");
        }
    }

    private void appendLineWithBudget(StringBuilder sb, String label, String val, int budget, AtomicInteger used, boolean allowSkip) {
        if (val == null || val.isBlank() || used.get() >= budget) return;
        int rem = budget - used.get();
        String candidate = label + val + "\n";
        int tokens = estimateTokens(candidate);
        if (tokens <= rem) { sb.append(candidate); used.addAndGet(tokens); return; }
        String compressed = label + compressText(val, Math.max(rem - estimateTokens(label + "\n"), 1)) + "\n";
        int ct = estimateTokens(compressed);
        if (ct <= rem) { sb.append(compressed); used.addAndGet(ct); return; }
        String fallback = label + "...\n";
        if (!allowSkip && rem > estimateTokens(fallback)) { sb.append(fallback); used.addAndGet(estimateTokens(fallback)); }
    }

    private void appendListWithBudget(StringBuilder sb, String label, List<String> items, int budget, AtomicInteger used, int maxItems) {
        if (items == null || items.isEmpty() || used.get() >= budget) return;
        String joined = String.join("、", items.stream().filter(i -> i != null && !i.isBlank()).limit(maxItems).toList());
        appendLineWithBudget(sb, label + "：", joined, budget, used, true);
    }

    private void appendRecentSummariesWithBudget(StringBuilder sb, List<MessageSummary> summaries, int budget,
            AtomicInteger used, int maxItems) {
        if (summaries == null || summaries.isEmpty() || used.get() >= budget) return;
        int rem = budget - used.get();
        int localUsed = estimateTokens("最近对话：\n");
        if (localUsed >= rem) return;
        StringBuilder out = new StringBuilder("最近对话：\n");
        int count = 0;
        for (MessageSummary s : summaries) {
            if (s == null || s.getUserMessage() == null || s.getUserMessage().isBlank()) continue;
            String line = "  - " + s.getUserMessage() + "\n";
            int lt = estimateTokens(line);
            if (localUsed + lt > rem) {
                String comp = "  - " + compressText(s.getUserMessage(), Math.max(rem - localUsed - estimateTokens("  - \n"), 1)) + "\n";
                int ct = estimateTokens(comp);
                if (localUsed + ct <= rem) { out.append(comp); localUsed += ct; count++; }
                break;
            }
            out.append(line);
            localUsed += lt;
            if (++count >= maxItems) break;
        }
        if (count > 0) { sb.append(out); used.addAndGet(localUsed); }
    }
}
