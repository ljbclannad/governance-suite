package com.lx.governance.aichat.service;

import com.lx.governance.aichat.client.RetrievalRewriteClient;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.RetrievalQuery;
import com.lx.governance.aichat.dto.RetrievalRewriteResult;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.metrics.AiChatMetrics;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class RetrievalQueryRewriteService {
    private static final int MAX_SUMMARY_COUNT = 2;
    private static final String[] SHORT_FOLLOW_UP_PREFIXES = {"还是没", "还是不", "仍然没", "依然没", "那接下来", "那怎么办",
            "那怎么做", "那还能", "还能继续", "还可以吗", "可以继续吗", "需要调整吗", "这个呢", "这样呢"};
    private static final String[] REFERENTIAL_PATTERNS = {"这种情况", "这个情况", "这样吃", "上次说的", "刚才说的",
            "刚刚说的", "前面提到的", "之前说的", "之前的记录", "上次的记录", "结合我的历史"};
    private ContextBudgetProperties properties = new ContextBudgetProperties();
    private RetrievalRewriteClient retrievalRewriteClient;
    private AiChatMetrics metrics;

    public RetrievalQueryRewriteService() {}
    public RetrievalQueryRewriteService(ContextBudgetProperties properties, RetrievalRewriteClient client) { this(properties, client, null); }
    public RetrievalQueryRewriteService(ContextBudgetProperties properties, RetrievalRewriteClient client, AiChatMetrics metrics) {
        if (properties != null) this.properties = properties;
        this.retrievalRewriteClient = client;
        this.metrics = metrics;
    }

    @Autowired public void setProperties(ContextBudgetProperties p) { if (p != null) this.properties = p; }
    @Autowired(required = false) public void setRetrievalRewriteClient(RetrievalRewriteClient c) { this.retrievalRewriteClient = c; }
    @Autowired(required = false) public void setMetrics(AiChatMetrics m) { this.metrics = m; }

    public RetrievalQuery rewrite(String message, SessionContext ctx, UserProfileDTO profile) {
        long start = System.currentTimeMillis();
        String norm = normalize(message);
        if (norm.isEmpty()) {
            return record(RetrievalQuery.builder().originalMessage(message).rewrittenQuery("")
                    .rewriteSource("BYPASS").rewriteReason("empty_message").build(), start);
        }
        List<String> parts = new ArrayList<>();
        appendIfPresent(parts, ctx != null ? ctx.getCurrentTopic() : null);
        appendIfPresent(parts, ctx != null ? ctx.getUserIntent() : null);
        if (ctx != null && ctx.getRecentSummaries() != null) {
            var sums = ctx.getRecentSummaries();
            for (int i = Math.max(0, sums.size() - MAX_SUMMARY_COUNT); i < sums.size(); i++) {
                if (sums.get(i) != null) appendIfPresent(parts, sums.get(i).getUserMessage());
            }
        }
        if (profile != null) {
            appendMapValues(parts, profile.getHealthProfile(), "disease", "goal", "chronicDisease", "healthGoal");
            appendMapValues(parts, profile.getBehaviorPreferences(), "dietPreference", "exerciseFrequency");
        }
        appendIfPresent(parts, norm);
        String ruleQuery = joinAndTrim(parts, norm);
        String src = ruleQuery.equals(norm) ? "BYPASS" : "RULE", reason = "RULE".equals(src) ? "context_enriched" : "original_message_sufficient";
        String llmReason = determineLlmReason(norm, ctx);
        if (llmReason == null) {
            return record(RetrievalQuery.builder().originalMessage(message).rewrittenQuery(ruleQuery).rewriteSource(src).rewriteReason(reason).build(), start);
        }
        RetrievalRewriteResult rr = retrievalRewriteClient.rewriteStructured(message, ctx, profile, ruleQuery);
        String llmQuery = rr == null ? null : rr.getRewrittenQuery();
        if (!isValidLlmRewrite(llmQuery, norm, ruleQuery)) {
            return record(RetrievalQuery.builder().originalMessage(message).rewrittenQuery(ruleQuery)
                    .rewriteSource("FALLBACK_RULE").rewriteReason("llm_invalid_or_empty").build(), start);
        }
        return record(RetrievalQuery.builder().originalMessage(message).rewrittenQuery(llmQuery).rewriteSource("LLM").rewriteReason(llmReason)
                .keywords(rr.getKeywords()).suggestedMemoryTypes(rr.getSuggestedMemoryTypes())
                .suggestedMinConfidence(rr.getSuggestedMinConfidence()).suggestedVerifiedOnly(rr.getSuggestedVerifiedOnly())
                .suggestedRecentDays(rr.getSuggestedRecentDays()).contextDependent(rr.getContextDependent())
                .structuredQuery(StructuredMemoryQuery.builder().originalMessage(message).semanticQuery(llmQuery).keywords(rr.getKeywords())
                        .filter(StructuredMemoryQuery.MemoryFilter.builder().memoryTypes(rr.getSuggestedMemoryTypes())
                                .minConfidence(rr.getSuggestedMinConfidence()).verifiedOnly(rr.getSuggestedVerifiedOnly())
                                .recentDays(rr.getSuggestedRecentDays()).build())
                        .filterExpression(rr.getFilterExpression()).planSource("LLM").planReason(llmReason)
                        .contextDependent(rr.getContextDependent()).build())
                .build(), start);
    }

    private RetrievalQuery record(RetrievalQuery r, long start) {
        if (metrics != null && r != null) metrics.recordRewrite(r.getRewriteSource(), r.getRewriteReason(), System.currentTimeMillis() - start);
        return r;
    }

    private String determineLlmReason(String norm, SessionContext ctx) {
        var cfg = properties.getMemory().getRewrite();
        if (!cfg.isEnabled() || retrievalRewriteClient == null) return null;
        if (cfg.isComplexOnly() && ctx != null && "complex".equalsIgnoreCase(ctx.getComplexity())) return "complex_context_rewrite";
        if (!cfg.isContextualSignalsEnabled()) return cfg.isComplexOnly() ? null : "context_signal_rewrite";
        return hasContextReference(norm, ctx) ? "context_signal_rewrite" : null;
    }

    boolean isContextDependentFollowUp(String msg, SessionContext ctx) {
        return properties.getMemory().getRewrite().isContextualSignalsEnabled() && hasContextReference(normalize(msg), ctx);
    }

    private boolean hasContextReference(String norm, SessionContext ctx) {
        if (ctx == null || norm.isEmpty() || ctx.getRecentSummaries() == null || ctx.getRecentSummaries().isEmpty()) return false;
        var sums = ctx.getRecentSummaries();
        boolean hasPrior = sums.subList(Math.max(0, sums.size() - MAX_SUMMARY_COUNT), sums.size()).stream()
                .filter(s -> s != null).map(s -> normalize(s.getUserMessage())).anyMatch(s -> !s.isEmpty() && !s.equals(norm));
        return hasPrior && (containsAny(norm, REFERENTIAL_PATTERNS)
                || (norm.length() <= properties.getMemory().getRewrite().getShortMessageThreshold() && startsWithAny(norm, SHORT_FOLLOW_UP_PREFIXES)));
    }

    private void appendMapValues(List<String> parts, Map<String, Object> src, String... keys) {
        if (src != null) for (String k : keys) if (src.get(k) != null) appendIfPresent(parts, String.valueOf(src.get(k)));
    }
    private void appendIfPresent(List<String> parts, String v) { String n = normalize(v); if (!n.isEmpty()) parts.add(n); }

    private String joinAndTrim(List<String> parts, String norm) {
        Set<String> dedup = new LinkedHashSet<>(parts);
        String joined = String.join(" ", dedup).trim();
        int max = properties.getMemory().getRewrite().getMaxQueryLength();
        if (joined.length() <= max) return joined;
        if (norm.length() >= max) return norm.substring(0, max).trim();
        dedup.remove(norm);
        String ctx = String.join(" ", dedup);
        return (ctx.substring(0, Math.min(ctx.length(), max - norm.length() - 1)).trim() + " " + norm).trim();
    }

    private boolean isValidLlmRewrite(String llmQuery, String norm, String ruleQuery) {
        String n = normalize(llmQuery);
        if (n.isEmpty() || n.length() > properties.getMemory().getRewrite().getMaxQueryLength()
                || startsWithAny(n, "建议你", "你可以", "可以", "应该", "需要")) return false;
        String base = normalize(ruleQuery);
        return base.isEmpty() ? n.equals(norm) : hasOverlap(n, base) || hasOverlap(n, norm);
    }

    private static boolean hasOverlap(String l, String r) {
        if (l.isEmpty() || r.isEmpty()) return false;
        for (String tok : r.split(" ")) if (!tok.isBlank() && l.contains(tok)) return true;
        return false;
    }

    private static boolean startsWithAny(String text, String... prefixes) { for (String p : prefixes) if (text.startsWith(p)) return true; return false; }
    private static boolean containsAny(String text, String... patterns) { for (String p : patterns) if (text.contains(p)) return true; return false; }
    private static String normalize(String text) { return text == null ? "" : text.replaceAll("[\\s,，。！？!?.；;：:]+", " ").trim(); }
}
