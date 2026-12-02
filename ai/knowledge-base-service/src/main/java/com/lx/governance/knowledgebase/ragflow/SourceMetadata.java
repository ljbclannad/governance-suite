package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.dto.UploadDocumentRequest;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.service.MedicalMetadataNormalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Year;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 不可变的上传来源快照；JSON 和标签仅在输入、持久化与 HTTP 边界转换。 */
public record SourceMetadata(String publisher, String version, String publishDate, Integer pageStart, Integer pageEnd,
                             String section, String contentType, List<String> populations,
                             String originalFile, String originalSha256) {
    public static final int MAX_TAG_CHARACTERS = 512;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Set<String> FIELDS = Set.of("publisher", "version", "publishDate", "pageStart", "pageEnd",
            "section", "contentType", "populations", "originalFile", "originalSha256");
    private static final Set<String> CONTENT_TYPES = Set.of("正文", "表格", "流程图", "目录", "参考文献", "混合");

    public SourceMetadata {
        publisher = text(publisher); version = text(version); publishDate = text(publishDate);
        section = text(section); contentType = text(contentType); originalFile = text(originalFile);
        originalSha256 = text(originalSha256);
        if ((pageStart == null) != (pageEnd == null)
                || (pageStart != null && (pageStart < 1 || pageEnd < pageStart))) throw invalid();
        if (contentType != null && !CONTENT_TYPES.contains(contentType)) throw invalid();
        if (version != null && version.contains(",")) throw invalid();
        if (publishDate != null) validateDate(publishDate);
        if (originalSha256 != null) {
            if (!originalSha256.matches("[a-fA-F0-9]{64}")) throw invalid();
            originalSha256 = originalSha256.toLowerCase(Locale.ROOT);
        }
        if (populations != null) {
            if (populations.isEmpty() || populations.size() > 20) throw invalid();
            Set<String> normalized = new LinkedHashSet<>();
            for (String item : populations) {
                if (item == null || item.isBlank() || item.length() > 80 || item.contains(",")) throw invalid();
                normalized.add(MedicalMetadataNormalizer.canonicalPopulation(item));
            }
            populations = List.copyOf(normalized);
        }
    }

    public static SourceMetadata parse(String raw) {
        if (raw == null || raw.isBlank()) raw = "{}";
        if (raw.length() > 8000) throw invalid();
        try {
            JsonNode node = JSON.readTree(raw);
            if (!node.isObject()) throw invalid();
            var names = node.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                if (!FIELDS.contains(name)) throw invalid();
                JsonNode value = node.get(name);
                if (name.equals("pageStart") || name.equals("pageEnd")) {
                    if (!value.isIntegralNumber() || !value.canConvertToInt()) throw invalid();
                } else if (name.equals("populations")) {
                    if (!value.isArray()) throw invalid();
                    for (JsonNode item : value) if (!item.isTextual()) throw invalid();
                } else if (!value.isTextual()) throw invalid();
            }
            List<String> populations = null;
            if (node.has("populations")) {
                populations = new ArrayList<>();
                for (JsonNode item : node.get("populations")) populations.add(item.asText());
            }
            return new SourceMetadata(string(node,"publisher"), string(node,"version"), string(node,"publishDate"),
                    node.has("pageStart") ? node.get("pageStart").asInt() : null,
                    node.has("pageEnd") ? node.get("pageEnd").asInt() : null,
                    string(node,"section"), string(node,"contentType"), populations,
                    string(node,"originalFile"), string(node,"originalSha256"));
        } catch (JsonProcessingException e) { throw invalid(); }
    }

    /** 结构化字段优先；缺失的版本、日期、人群从本次上传标签补齐，随后固定为来源快照。 */
    public static void normalizeUpload(UploadDocumentRequest request) {
        String safeTags = RagflowStore.safeTags(request.getTags());
        SourceMetadata source = parse(request.getSourceMetadata()).withTagDefaults(safeTags);
        String tags = source.toTags(safeTags);
        request.setSourceMetadata(source.toJson());
        request.setTags(tags);
    }

    private SourceMetadata withTagDefaults(String tags) {
        List<String> people = populations;
        if (people == null) {
            people = tokens(tags).stream().filter(t -> t.startsWith("population:"))
                    .map(t -> t.substring("population:".length())).toList();
            if (people.isEmpty()) people = null;
        }
        return new SourceMetadata(publisher, version != null ? version : scalarTag(tags,"version"),
                publishDate != null ? publishDate : scalarTag(tags,"publish_date"), pageStart, pageEnd,
                section, contentType, people, originalFile, originalSha256);
    }

    public String toTags(String raw) {
        Set<String> tags = new LinkedHashSet<>(tokens(raw));
        if (version != null) { tags.removeIf(t -> t.startsWith("version:")); tags.add("version:" + version); }
        if (publishDate != null) {
            tags.removeIf(t -> t.startsWith("publish_date:"));
            if (publishDate.length() == 10) tags.add("publish_date:" + publishDate);
        }
        if (populations != null) {
            tags.removeIf(t -> t.startsWith("population:"));
            populations.forEach(p -> tags.add("population:" + p));
        }
        return validateTags(String.join(",", tags));
    }

    public static String validateTags(String tags) {
        if (tags.codePointCount(0, tags.length()) > MAX_TAG_CHARACTERS)
            throw new IllegalArgumentException("合并后的标签超过 512 字符，请减少标签或人群数量");
        return tags;
    }

    public boolean isEmpty() { return toMap().isEmpty(); }
    public String toJson() {
        try { return JSON.writeValueAsString(toMap()); }
        catch (JsonProcessingException e) { throw invalid(); }
    }
    public Map<String, Object> toMap() {
        Map<String, Object> values = new LinkedHashMap<>();
        put(values,"publisher",publisher); put(values,"version",version); put(values,"publishDate",publishDate);
        put(values,"pageStart",pageStart); put(values,"pageEnd",pageEnd); put(values,"section",section);
        put(values,"contentType",contentType); put(values,"populations",populations);
        put(values,"originalFile",originalFile); put(values,"originalSha256",originalSha256);
        return values;
    }

    /** 明确区分不可变来源快照与当前治理视图；后者仅供本地详情、检索和引用。 */
    public record DocumentView(SourceMetadata sourceSnapshot, SourceMetadata effectiveSource, String title, String reviewStatus) {
        public Map<String, Object> evidence() {
            Map<String, Object> values = effectiveSource.toMap();
            values.put("title",title); values.put("reviewStatus",reviewStatus);
            return values;
        }
    }

    public static DocumentView current(KnowledgeDocument doc) {
        SourceMetadata snapshot = parse(doc.getSourceMetadata());
        String version = scalarTag(doc.getTags(),"version");
        String date = scalarTag(doc.getTags(),"publish_date");
        SourceMetadata effective = new SourceMetadata(snapshot.publisher, version != null ? version : snapshot.version,
                date != null ? date : snapshot.publishDate, snapshot.pageStart, snapshot.pageEnd, snapshot.section,
                snapshot.contentType, snapshot.populations, snapshot.originalFile, snapshot.originalSha256);
        return new DocumentView(snapshot,effective,doc.getTitle(),doc.getReviewStatus());
    }

    public static Map<String, Object> evidence(KnowledgeDocument doc) { return current(doc).evidence(); }
    public static String tags(String existing, String raw) { return parse(raw).toTags(existing); }

    private static List<String> tokens(String raw) {
        return Arrays.stream((raw == null ? "" : raw).split(",")).map(String::trim).filter(t -> !t.isEmpty()).distinct().toList();
    }
    private static String scalarTag(String raw, String key) {
        List<String> values = tokens(raw).stream().filter(t -> t.startsWith(key + ":"))
                .map(t -> t.substring(key.length() + 1).trim()).distinct().toList();
        if (values.size() > 1) throw new IllegalArgumentException("同一来源字段存在冲突标签：" + key);
        return values.isEmpty() ? null : values.get(0);
    }
    private static String string(JsonNode node, String key) { return node.has(key) ? node.get(key).asText() : null; }
    private static String text(String value) {
        if (value == null) return null;
        if (value.isBlank() || value.length() > 500) throw invalid();
        return value.trim();
    }
    private static void put(Map<String, Object> values, String key, Object value) { if (value != null) values.put(key,value); }
    private static void validateDate(String date) {
        try {
            if (date.matches("\\d{4}")) Year.parse(date);
            else if (date.matches("\\d{4}-\\d{2}")) YearMonth.parse(date);
            else if (date.matches("\\d{4}-\\d{2}-\\d{2}")) LocalDate.parse(date);
            else throw invalid();
        } catch (DateTimeException e) { throw invalid(); }
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("sourceMetadata 字段、类型、日期或页码范围无效；审核状态请使用治理接口");
    }
}
