package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class StructuredMemoryQueryValidator {
    private static final Set<String> ALLOWED_MEMORY_TYPES = Set.of("SYMPTOM", "ALLERGY", "MEDICATION", "DIET", "PREFERENCE", "OTHER");
    private static final Set<String> ALLOWED_FIELDS = Set.of(
            "memoryType", "memoryTypes", "memoryKey", "memoryContent", "sourceMessage",
            "confidenceScore", "minConfidence", "verifiedOnly", "recentDays");
    private static final Set<String> ALLOWED_OPS = Set.of("EQ", "IN", "GTE", "LTE", "CONTAINS");

    public StructuredMemoryQuery validate(StructuredMemoryQuery query) {
        if (query == null) {
            return StructuredMemoryQuery.builder().semanticQuery("").filter(StructuredMemoryQuery.MemoryFilter.builder().build()).build();
        }
        var filter = query.getFilter() != null ? query.getFilter() : StructuredMemoryQuery.MemoryFilter.builder().build();
        Set<String> sanitizedTypes = new LinkedHashSet<>();
        if (filter.getMemoryTypes() != null) {
            for (String type : filter.getMemoryTypes()) {
                if (type != null && ALLOWED_MEMORY_TYPES.contains(type.trim().toUpperCase())) sanitizedTypes.add(type.trim().toUpperCase());
            }
        }
        Double minConfidence = clamp(filter.getMinConfidence(), 0.0, 1.0);
        Integer recentDays = clampInt(filter.getRecentDays(), 1, 365);
        var expr = sanitizeExpression(query.getFilterExpression());
        if ((expr == null || (expr.getClauses().isEmpty() && expr.getExpressions().isEmpty()))
                && (!sanitizedTypes.isEmpty() || minConfidence != null || filter.getVerifiedOnly() != null || recentDays != null)) {
            expr = buildExpressionFromFixedFilter(sanitizedTypes, minConfidence, filter.getVerifiedOnly(), recentDays);
        }
        return StructuredMemoryQuery.builder()
                .originalMessage(query.getOriginalMessage()).semanticQuery(normalize(query.getSemanticQuery()))
                .keywords(query.getKeywords() != null ? query.getKeywords() : List.of())
                .filter(StructuredMemoryQuery.MemoryFilter.builder().memoryTypes(sanitizedTypes)
                        .minConfidence(minConfidence).verifiedOnly(filter.getVerifiedOnly()).recentDays(recentDays).build())
                .filterExpression(expr).planSource(query.getPlanSource()).planReason(query.getPlanReason())
                .contextDependent(query.getContextDependent()).build();
    }

    static StructuredMemoryQuery.FilterExpression buildExpressionFromFixedFilter(
            Set<String> memoryTypes, Double minConfidence, Boolean verifiedOnly, Integer recentDays) {
        List<StructuredMemoryQuery.FilterClause> clauses = new ArrayList<>();
        if (memoryTypes != null && !memoryTypes.isEmpty()) clauses.add(clause("memoryType", "IN", new ArrayList<>(memoryTypes)));
        if (minConfidence != null) clauses.add(clause("confidenceScore", "GTE", List.of(String.valueOf(minConfidence))));
        if (verifiedOnly != null) clauses.add(clause("verifiedOnly", "EQ", List.of(String.valueOf(verifiedOnly))));
        if (recentDays != null) clauses.add(clause("recentDays", "LTE", List.of(String.valueOf(recentDays))));
        return StructuredMemoryQuery.FilterExpression.builder().operator("AND").clauses(clauses).build();
    }

    private static StructuredMemoryQuery.FilterClause clause(String field, String op, List<String> values) {
        return StructuredMemoryQuery.FilterClause.builder().field(field).op(op).values(values).build();
    }

    private StructuredMemoryQuery.FilterExpression sanitizeExpression(StructuredMemoryQuery.FilterExpression expr) {
        if (expr == null) return null;
        List<StructuredMemoryQuery.FilterClause> clauses = new ArrayList<>();
        for (var c : expr.getClauses() != null ? expr.getClauses() : List.<StructuredMemoryQuery.FilterClause>of()) {
            if (c == null) continue;
            String field = normalize(c.getField()), op = normalize(c.getOp()).toUpperCase();
            List<String> values = c.getValues() != null ? c.getValues() : List.of();
            if (!ALLOWED_FIELDS.contains(field) || !ALLOWED_OPS.contains(op) || values.isEmpty()) continue;
            List<String> clean = sanitizeClauseValues(field, values);
            if (!clean.isEmpty()) clauses.add(clause(field, op, clean));
        }
        List<StructuredMemoryQuery.FilterExpression> children = new ArrayList<>();
        for (var child : expr.getExpressions() != null ? expr.getExpressions() : List.<StructuredMemoryQuery.FilterExpression>of()) {
            var clean = sanitizeExpression(child);
            if (clean != null) children.add(clean);
        }
        if (clauses.isEmpty() && children.isEmpty()) return null;
        String operator = "OR".equalsIgnoreCase(normalize(expr.getOperator())) ? "OR" : "AND";
        return StructuredMemoryQuery.FilterExpression.builder().operator(operator).clauses(clauses).expressions(children).build();
    }

    private List<String> sanitizeClauseValues(String field, List<String> values) {
        List<String> sanitized = new ArrayList<>();
        for (String raw : values) {
            String val = normalize(raw);
            if (val.isEmpty()) continue;
            switch (field) {
                case "memoryTypes", "memoryType" -> {
                    String upper = val.toUpperCase();
                    if (ALLOWED_MEMORY_TYPES.contains(upper)) sanitized.add(upper);
                }
                case "minConfidence", "confidenceScore" -> {
                    try { sanitized.add(String.valueOf(clamp(Double.parseDouble(val), 0.0, 1.0))); } catch (NumberFormatException ignored) {}
                }
                case "verifiedOnly" -> {
                    if ("true".equalsIgnoreCase(val) || "false".equalsIgnoreCase(val)) sanitized.add(String.valueOf(Boolean.parseBoolean(val)));
                }
                case "recentDays" -> {
                    try { sanitized.add(String.valueOf(clampInt(Integer.parseInt(val), 1, 365))); } catch (NumberFormatException ignored) {}
                }
                case "memoryKey", "memoryContent", "sourceMessage" -> sanitized.add(val);
                default -> {}
            }
        }
        return sanitized;
    }

    private static String normalize(String v) { return v == null ? "" : v.trim(); }
    private static Double clamp(Double v, double min, double max) { return v == null ? null : Math.max(min, Math.min(max, v)); }
    private static Integer clampInt(Integer v, int min, int max) { return v == null ? null : Math.max(min, Math.min(max, v)); }
}
