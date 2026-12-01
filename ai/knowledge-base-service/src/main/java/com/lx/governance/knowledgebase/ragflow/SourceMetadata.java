package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 来源事实由导入者核对；审核状态始终读取本地治理记录，不接受上传者声明。 */
public final class SourceMetadata {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("publisher", "version", "publishDate", "pageStart", "pageEnd",
            "section", "contentType", "populations", "originalFile", "originalSha256");
    private static final Set<String> CONTENT_TYPES = Set.of("正文", "表格", "流程图", "目录", "参考文献", "混合");
    private SourceMetadata() { }

    public static Map<String, Object> parse(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        if (raw.length() > 8000) throw invalid();
        try {
            JsonNode node = JSON.readTree(raw);
            if (!node.isObject()) throw invalid();
            Map<String, Object> result = new LinkedHashMap<>();
            var names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!FIELDS.contains(name)) throw invalid();
                JsonNode value = node.get(name);
                if (name.equals("pageStart") || name.equals("pageEnd")) {
                    if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) throw invalid();
                    result.put(name, value.asInt());
                } else if (name.equals("populations")) {
                    if (!value.isArray() || value.isEmpty() || value.size() > 20) throw invalid();
                    for (JsonNode item : value) if (!item.isTextual() || item.asText().isBlank()
                            || item.asText().length() > 80 || item.asText().contains(",")) throw invalid();
                    result.put(name, JSON.convertValue(value, List.class));
                } else {
                    if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > 500) throw invalid();
                    result.put(name, value.asText().trim());
                }
            }
            if (result.containsKey("pageStart") != result.containsKey("pageEnd")) throw invalid();
            if (result.containsKey("pageStart") && (int) result.get("pageStart") > (int) result.get("pageEnd")) throw invalid();
            if (result.containsKey("contentType") && !CONTENT_TYPES.contains(result.get("contentType"))) throw invalid();
            if (result.containsKey("originalSha256") && !result.get("originalSha256").toString().matches("[a-fA-F0-9]{64}")) throw invalid();
            if (result.containsKey("version") && result.get("version").toString().contains(",")) throw invalid();
            if (result.containsKey("publishDate")) validateDate(result.get("publishDate").toString());
            return result;
        } catch (JsonProcessingException | DateTimeException e) { throw invalid(); }
    }

    private static void validateDate(String date) {
        if (date.matches("\\d{4}")) Year.parse(date);
        else if (date.matches("\\d{4}-\\d{2}")) YearMonth.parse(date);
        else if (date.matches("\\d{4}-\\d{2}-\\d{2}")) LocalDate.parse(date);
        else throw invalid();
    }

    public static String canonical(String raw) {
        try { return JSON.writeValueAsString(parse(raw)); }
        catch (JsonProcessingException e) { throw invalid(); }
    }

    public static Map<String, Object> evidence(KnowledgeDocument doc) {
        Map<String, Object> result = new LinkedHashMap<>(parse(doc.getSourceMetadata()));
        result.put("title", doc.getTitle());
        result.put("reviewStatus", doc.getReviewStatus());
        // 治理接口更新的版本和日期优先，防止展示已被修正的上传信息。
        Map<String, String> tags = RagflowStore.tags(doc.getTags());
        if (tags.containsKey("version")) result.put("version", tags.get("version"));
        if (tags.containsKey("publish_date")) result.put("publishDate", tags.get("publish_date"));
        return result;
    }

    public static String tags(String existing, String raw) {
        Map<String, Object> metadata = parse(raw);
        Map<String, String> tags = new LinkedHashMap<>();
        if (metadata.containsKey("version")) tags.put("version", metadata.get("version").toString());
        if (metadata.containsKey("publishDate") && metadata.get("publishDate").toString().length() == 10)
            tags.put("publish_date", metadata.get("publishDate").toString());
        if (metadata.containsKey("publishDate")) {
            existing = String.join(",", List.of((existing == null ? "" : existing).split(",")).stream()
                    .filter(t -> !t.trim().startsWith("publish_date:")).toList());
        }
        String merged = RagflowStore.mergeTags(existing, tags);
        if (metadata.containsKey("populations")) {
            // 结构化人群是该字段的唯一来源，不能保留冲突的旧标签。
            merged = String.join(",", List.of(merged.split(",")).stream().filter(t -> !t.trim().startsWith("population:")).toList());
            for (Object population : (List<?>) metadata.get("populations")) merged += ",population:" + population;
        }
        return merged;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("sourceMetadata 字段、类型、日期或页码范围无效；审核状态请使用治理接口");
    }
}
