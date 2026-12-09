package com.lx.governance.aichat.service;

import com.lx.governance.aichat.context.PromptBudgetPolicy;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.RetrievalQuery;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.util.MessageValidator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
@RequiredArgsConstructor
public class LayeredMemoryOrchestrator {
    private static final Set<String> TYPED_SOURCES = Set.of("DIET", "PREFERENCE", "MEDICATION", "ALLERGY", "SYMPTOM", "OTHER");
    private final MemoryService memoryService;
    private final RetrievalQueryRewriteService rewriteService;
    private final IntentMemoryFilterStrategy filterStrategy;
    private final MemorySelfQueryPlanner planner;
    private final PromptBudgetPolicy budgetPolicy;

    public LayeredMemories loadMemories(String groupId, String customerId, String message,
            SessionContext ctx, UserProfileDTO profile, boolean memoryEnabled, int retrievalCount) {
        List<String> shortTerm = extractShortTermMemories(ctx);
        String complexity = ctx != null ? ctx.getComplexity() : null;
        if (!memoryEnabled || retrievalCount == 0 || !MessageValidator.shouldRetrieveMemoriesByRule(message)
                || ("simple".equalsIgnoreCase(complexity) && !rewriteService.isContextDependentFollowUp(message, ctx))) {
            return LayeredMemories.builder().shortTermMemories(shortTerm).longTermMemories(List.of()).build();
        }
        RetrievalQuery rq = rewriteService.rewrite(message, ctx, profile);
        var base = filterStrategy.decide(ctx);
        var mergedFilter = base == null ? IntentMemoryFilterStrategy.MemoryFilterDecision.builder().build()
                : IntentMemoryFilterStrategy.MemoryFilterDecision.builder()
                        .memoryTypes(MemorySelfQueryPlanner.mergeMemoryTypes(base.getMemoryTypes(), rq.getSuggestedMemoryTypes()))
                        .minConfidence(base.getMinConfidence()).verifiedOnly(base.getVerifiedOnly())
                        .recentDays(MemorySelfQueryPlanner.mergeRecentDays(base.getRecentDays(), rq.getSuggestedRecentDays(),
                                Boolean.TRUE.equals(rq.getContextDependent())))
                        .strategyName(base.getStrategyName()).build();
        StructuredMemoryQuery sq = planner.plan(message, rq, mergedFilter);
        String retrievalText = mergeRetrievalQuery(sq.getSemanticQuery(), sq.getKeywords());
        log.info("长期记忆检索策略 - query: {}, source: {}, reason: {}, keywords: {}, suggestedTypes: {}, suggestedRecentDays: {}, contextDependent: {}, finalTypes: {}, finalRecentDays: {}, finalMinConfidence: {}, finalVerifiedOnly: {}",
                retrievalText, sq.getPlanSource(), sq.getPlanReason(), sq.getKeywords(),
                rq.getSuggestedMemoryTypes(), rq.getSuggestedRecentDays(), sq.getContextDependent(),
                sq.getFilter().getMemoryTypes(), sq.getFilter().getRecentDays(),
                sq.getFilter().getMinConfidence(), sq.getFilter().getVerifiedOnly());
        List<MemoryItemDTO> longTerm = memoryService.retrieveMemories(groupId, customerId, sq.toBuilder().semanticQuery(retrievalText).build());
        return LayeredMemories.builder().shortTermMemories(shortTerm)
                .longTermMemories(trimLongTermMemories(longTerm, ctx, sq, retrievalCount)).build();
    }

    private String mergeRetrievalQuery(String rewrittenQuery, List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) return rewrittenQuery;
        LinkedHashSet<String> segments = new LinkedHashSet<>();
        if (rewrittenQuery != null && !rewrittenQuery.isBlank()) segments.add(rewrittenQuery.trim());
        String lower = rewrittenQuery == null ? "" : rewrittenQuery.toLowerCase();
        for (String k : keywords) {
            if (k != null && !k.isBlank() && !lower.contains(k.toLowerCase())) segments.add(k.trim());
            if (segments.size() >= 4) break;
        }
        return String.join(" ", segments).trim();
    }

    List<String> extractShortTermMemories(SessionContext ctx) {
        List<String> list = new ArrayList<>();
        if (ctx == null) return list;
        if (ctx.getCurrentTopic() != null && !ctx.getCurrentTopic().isBlank()) list.add("当前话题: " + ctx.getCurrentTopic());
        if (ctx.getUserIntent() != null && !ctx.getUserIntent().isBlank()) list.add("用户意图: " + ctx.getUserIntent());
        if (ctx.getPendingQuestions() != null) {
            ctx.getPendingQuestions().stream().filter(q -> q != null && !q.isBlank()).limit(2).forEach(q -> list.add("待确认: " + q));
        }
        if (ctx.getRecentSummaries() != null) {
            int start = Math.max(0, ctx.getRecentSummaries().size() - 3);
            for (int i = start; i < ctx.getRecentSummaries().size(); i++) {
                MessageSummary s = ctx.getRecentSummaries().get(i);
                if (s != null && s.getUserMessage() != null && !s.getUserMessage().isBlank()) list.add("最近对话: " + s.getUserMessage());
            }
        }
        return list;
    }

    List<MemoryItemDTO> trimLongTermMemories(List<MemoryItemDTO> memories, SessionContext ctx,
            StructuredMemoryQuery sq, int retrievalCount) {
        if (memories == null || memories.isEmpty()) return List.of();
        Set<String> preferred = sq != null && sq.getFilter() != null ? sq.getFilter().getMemoryTypes() : Set.of();
        int budget = budgetPolicy.resolve(ctx != null ? ctx.getComplexity() : null).getLongTermMemoryBudget();
        Comparator<MemoryItemDTO> cmp = Comparator
                .comparingInt((MemoryItemDTO m) -> sourcePriority(m, preferred))
                .thenComparing((MemoryItemDTO m) -> m.getSimilarity() != null ? m.getSimilarity() : 0D, Comparator.reverseOrder())
                .thenComparing((MemoryItemDTO m) -> m.getConfidenceScore() != null ? m.getConfidenceScore() : 0D, Comparator.reverseOrder());
        List<MemoryItemDTO> selected = new ArrayList<>();
        int used = 0;
        for (MemoryItemDTO m : memories.stream().sorted(cmp).toList()) {
            if (m == null || m.getContent() == null || m.getContent().isBlank()) continue;
            if (selected.size() >= retrievalCount) break;
            int est = estimateTokens(m.getContent());
            if (!selected.isEmpty() && used + est > budget) break;
            selected.add(m);
            used += est;
        }
        log.info("长期记忆二次裁剪完成 - before: {}, after: {}, preferredTypes: {}, budget: {}, usedTokens: {}",
                memories.size(), selected.size(), preferred, budget, used);
        return selected;
    }

    private int sourcePriority(MemoryItemDTO memory, Set<String> preferred) {
        String source = memory != null && memory.getSource() != null ? memory.getSource().trim().toUpperCase() : "";
        if (preferred != null && !preferred.isEmpty() && preferred.stream().filter(t -> t != null)
                .map(t -> t.trim().toUpperCase()).anyMatch(source::equals)) return 0;
        if (TYPED_SOURCES.contains(source)) return 1;
        if ("RECENT_CACHE".equals(source)) return 2;
        return "KEYWORD".equals(source) ? 3 : 4;
    }

    private int estimateTokens(String text) {
        if (text == null || text.isBlank()) return 0;
        int zh = 0, other = 0;
        for (char c : text.toCharArray()) { if (c >= 0x4E00 && c <= 0x9FA5) zh++; else other++; }
        return (int) (zh * 1.5 + other * 0.25);
    }
}
