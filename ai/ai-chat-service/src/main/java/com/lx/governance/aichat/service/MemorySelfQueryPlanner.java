package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.RetrievalQuery;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class MemorySelfQueryPlanner {
    private final StructuredMemoryQueryValidator validator;

    public MemorySelfQueryPlanner(StructuredMemoryQueryValidator validator) { this.validator = validator; }

    public StructuredMemoryQuery plan(String originalMessage, RetrievalQuery rq,
            IntentMemoryFilterStrategy.MemoryFilterDecision base) {
        Set<String> types = mergeMemoryTypes(base != null ? base.getMemoryTypes() : null, rq != null ? rq.getSuggestedMemoryTypes() : null);
        Double conf = mergeMinConfidence(base != null ? base.getMinConfidence() : null, rq != null ? rq.getSuggestedMinConfidence() : null);
        Boolean verified = mergeVerifiedOnly(base != null ? base.getVerifiedOnly() : null, rq != null ? rq.getSuggestedVerifiedOnly() : null);
        Integer days = mergeRecentDays(base != null ? base.getRecentDays() : null, rq != null ? rq.getSuggestedRecentDays() : null,
                rq != null && Boolean.TRUE.equals(rq.getContextDependent()));

        return validator.validate(StructuredMemoryQuery.builder()
                .originalMessage(originalMessage)
                .semanticQuery(rq != null ? rq.getRewrittenQuery() : originalMessage)
                .keywords(rq != null ? rq.getKeywords() : List.of())
                .filter(StructuredMemoryQuery.MemoryFilter.builder()
                        .memoryTypes(types).minConfidence(conf).verifiedOnly(verified).recentDays(days).build())
                .filterExpression(StructuredMemoryQueryValidator.buildExpressionFromFixedFilter(types, conf, verified, days))
                .planSource(rq != null ? rq.getRewriteSource() : "BYPASS")
                .planReason(rq != null ? rq.getRewriteReason() : "no_rewrite")
                .contextDependent(rq != null ? rq.getContextDependent() : null).build());
    }

    static Set<String> mergeMemoryTypes(Set<String> base, Set<String> suggested) {
        if (suggested == null || suggested.isEmpty()) return base != null ? new LinkedHashSet<>(base) : new LinkedHashSet<>();
        if (base == null || base.isEmpty()) return new LinkedHashSet<>(suggested);
        Set<String> intersection = new LinkedHashSet<>(base);
        intersection.retainAll(suggested);
        return intersection.isEmpty() ? new LinkedHashSet<>(base) : intersection;
    }

    static Integer mergeRecentDays(Integer base, Integer suggested, boolean contextDependent) {
        if (suggested == null || suggested <= 0) suggested = null;
        Integer merged = (base == null || base <= 0) ? suggested : (suggested == null ? base : Math.min(base, suggested));
        return contextDependent ? (merged == null || merged <= 0 ? 30 : Math.min(merged, 30)) : merged;
    }

    private Double mergeMinConfidence(Double base, Double suggested) {
        return suggested == null ? base : (base == null ? suggested : Math.max(base, suggested));
    }

    private Boolean mergeVerifiedOnly(Boolean base, Boolean suggested) {
        if (Boolean.TRUE.equals(base) || Boolean.TRUE.equals(suggested)) return true;
        return base != null ? base : suggested;
    }
}
