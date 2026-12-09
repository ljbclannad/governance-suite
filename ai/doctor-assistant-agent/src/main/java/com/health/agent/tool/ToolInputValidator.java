package com.health.agent.tool;

import com.health.agent.exception.AgentException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ToolInputValidator {
    public Map<String, Object> validateAndNormalize(Tool tool, Map<String, Object> rawInput) {
        Map<String, Object> schema = tool.getInputSchema();
        Map<String, Object> input = rawInput == null ? Map.of() : rawInput;
        if (schema == null || schema.isEmpty()) return input;
        List<String> unknown = input.keySet().stream().filter(f -> !schema.containsKey(f)).toList();
        if (!unknown.isEmpty()) throw invalid("包含未定义字段 %s".formatted(unknown));
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : schema.entrySet()) {
            String field = entry.getKey();
            if (!(entry.getValue() instanceof Map<?, ?> rawRules)) throw invalid("字段 `%s` 的 schema 定义非法".formatted(field));
            @SuppressWarnings("unchecked") Map<String, Object> rules = (Map<String, Object>) rawRules;
            Object value = input.containsKey(field) ? input.get(field) : rules.get("default");
            if (Boolean.TRUE.equals(rules.get("required")) && value == null) throw invalid("缺少必填字段 `%s`".formatted(field));
            if (value != null) normalized.put(field, normalizeValue(field, value, rules));
        }
        return normalized;
    }

    private Object normalizeValue(String field, Object value, Map<String, Object> rules) {
        String type = String.valueOf(rules.getOrDefault("type", "string"));
        return switch (type) {
            case "string" -> normalizeString(field, value, rules);
            case "integer" -> normalizeInteger(field, value, rules);
            case "number" -> normalizeNumber(field, value, rules);
            case "array" -> normalizeArray(field, value, rules);
            default -> throw invalid("字段 `%s` 的类型 `%s` 不受支持".formatted(field, type));
        };
    }

    private String normalizeString(String field, Object value, Map<String, Object> rules) {
        if (!(value instanceof String s)) throw invalid("字段 `%s` 必须是字符串".formatted(field));
        Number maxLen = asNumber(rules.get("maxLength"));
        if (maxLen != null && s.length() > maxLen.intValue()) throw invalid("字段 `%s` 长度超过限制 %d".formatted(field, maxLen.intValue()));
        return s;
    }

    private Integer normalizeInteger(String field, Object value, Map<String, Object> rules) {
        if (!(value instanceof Number n)) throw invalid("字段 `%s` 必须是整数".formatted(field));
        int v = value instanceof Integer i ? i : n.intValue();
        applyRange(field, v, rules);
        return v;
    }

    private Double normalizeNumber(String field, Object value, Map<String, Object> rules) {
        if (!(value instanceof Number n)) throw invalid("字段 `%s` 必须是数字".formatted(field));
        double v = n.doubleValue();
        applyRange(field, v, rules);
        return v;
    }

    @SuppressWarnings("unchecked")
    private List<Object> normalizeArray(String field, Object value, Map<String, Object> rules) {
        if (!(value instanceof List<?> list)) throw invalid("字段 `%s` 必须是数组".formatted(field));
        Number minItems = asNumber(rules.get("minItems")), maxItems = asNumber(rules.get("maxItems"));
        if (minItems != null && list.size() < minItems.intValue()) throw invalid("字段 `%s` 元素数量少于限制 %d".formatted(field, minItems.intValue()));
        if (maxItems != null && list.size() > maxItems.intValue()) throw invalid("字段 `%s` 元素数量超过限制 %d".formatted(field, maxItems.intValue()));
        String itemType = rules.get("itemType") != null ? String.valueOf(rules.get("itemType")) : null;
        if (itemType == null) return new ArrayList<>((List<Object>) list);
        List<Object> out = new ArrayList<>(list.size());
        for (Object el : list) out.add(normalizeValue(field + "[]", el, Map.of("type", itemType)));
        return out;
    }

    private void applyRange(String field, double value, Map<String, Object> rules) {
        Number min = asNumber(rules.get("min")), max = asNumber(rules.get("max"));
        if (min != null && value < min.doubleValue()) throw invalid("字段 `%s` 不能小于 %s".formatted(field, min));
        if (max != null && value > max.doubleValue()) throw invalid("字段 `%s` 不能大于 %s".formatted(field, max));
    }

    private Number asNumber(Object v) { return v instanceof Number n ? n : null; }
    private AgentException invalid(String msg) { return new AgentException("INVALID_TOOL_INPUT: " + msg); }
}
