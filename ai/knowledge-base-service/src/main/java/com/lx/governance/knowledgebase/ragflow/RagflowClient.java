package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** RAGFlow 1.0 HTTP 契约；不接入聊天或 Agent 接口，不在客户端自动重试。 */
@Component
public class RagflowClient {
    private final RagflowProperties properties;
    private final ObjectMapper json;
    private final HttpClient http;

    public RagflowClient(RagflowProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public String findDataset(String name) {
        return uniqueId(list("/datasets?name=" + encode(name), null), name);
    }

    public void validateDatasetConfiguration() {
        if (properties.getEmbeddingModel().isBlank()) throw new RagflowException("EMBEDDING_NOT_CONFIGURED", false);
        parserConfiguration();
    }

    private JsonNode parserConfiguration() {
        try {
            JsonNode configuration = json.readTree(properties.getParserConfigJson());
            if (configuration == null || !configuration.isObject())
                throw new RagflowException("INVALID_PARSER_CONFIGURATION", false);
            return configuration;
        } catch (IOException | IllegalArgumentException e) {
            throw new RagflowException("INVALID_PARSER_CONFIGURATION", false);
        }
    }

    public String createDataset(String name) {
        validateDatasetConfiguration();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("permission", "me");
        body.put("embedding_model", properties.getEmbeddingModel());
        body.put("parse_type", 1);
        body.put("parser_id", "general");
        body.put("parser_config", parserConfiguration());
        return requiredText(request("POST", "/datasets", body, properties.getSyncTimeout()), "id");
    }

    public String findDocument(String datasetId, String name) {
        return uniqueId(list("/datasets/" + segment(datasetId) + "/documents?keywords=" + encode(name), "docs"), name);
    }

    public String upload(String datasetId, String name, Path file) {
        try {
            String boundary = "kb-" + UUID.randomUUID();
            byte[] header = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                    + segment(name) + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8);
            HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.concat(
                    HttpRequest.BodyPublishers.ofByteArray(header), HttpRequest.BodyPublishers.ofFile(file),
                    HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
            JsonNode data = send("POST", "/datasets/" + segment(datasetId) + "/documents", body,
                    "multipart/form-data; boundary=" + boundary, properties.getSyncTimeout());
            if (!data.isArray() || data.size() != 1) throw new RagflowException("INVALID_UPLOAD_RESPONSE", false);
            return requiredText(data.get(0), "id");
        } catch (IOException e) {
            throw new RagflowException("SOURCE_FILE_UNAVAILABLE", false);
        }
    }

    public JsonNode document(String datasetId, String documentId) {
        List<JsonNode> docs = list("/datasets/" + segment(datasetId) + "/documents?id=" + encode(documentId), "docs");
        return docs.stream().filter(d -> documentId.equals(d.path("id").asText())).findFirst()
                .orElseThrow(() -> new RagflowException("REMOTE_DOCUMENT_MISSING", false));
    }

    public void updateSourceMetadata(String datasetId, String documentId, Map<String, Object> metadata) {
        request("PATCH", "/datasets/" + segment(datasetId) + "/documents/" + segment(documentId),
                Map.of("meta_fields", metadata), properties.getSyncTimeout());
    }

    public void parse(String datasetId, String documentId) {
        request("POST", "/datasets/" + segment(datasetId) + "/chunks",
                Map.of("document_ids", List.of(documentId)), properties.getSyncTimeout());
    }

    public List<JsonNode> chunks(String datasetId, String documentId) {
        return list("/datasets/" + segment(datasetId) + "/documents/" + segment(documentId) + "/chunks?", "chunks");
    }

    public void deleteDocument(String datasetId, String documentId) {
        // 先查再删：重启后已删除的目标也可以完成清理任务。
        boolean exists = list("/datasets/" + segment(datasetId) + "/documents?id=" + encode(documentId), "docs")
                .stream().anyMatch(d -> documentId.equals(d.path("id").asText()));
        if (exists) request("DELETE", "/datasets/" + segment(datasetId) + "/documents",
                Map.of("ids", List.of(documentId)), properties.getSyncTimeout());
    }

    public void deleteDataset(String datasetId) {
        boolean exists = list("/datasets?id=" + encode(datasetId), null).stream()
                .anyMatch(d -> datasetId.equals(d.path("id").asText()));
        if (exists) request("DELETE", "/datasets", Map.of("ids", List.of(datasetId)), properties.getSyncTimeout());
    }

    public List<JsonNode> retrieve(Map<String, Object> body) {
        JsonNode data = request("POST", "/retrieval", body, properties.getSearchTimeout());
        JsonNode chunks = data.path("chunks");
        if (!chunks.isArray()) throw new RagflowException("INVALID_RETRIEVAL_RESPONSE", false);
        List<JsonNode> result = new ArrayList<>();
        chunks.forEach(result::add);
        return result;
    }

    private List<JsonNode> list(String path, String field) {
        List<JsonNode> result = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        long deadline = System.nanoTime() + properties.getSyncTimeout().toNanos();
        for (int page = 1; page <= properties.getMaxPages(); page++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new RagflowException("PAGINATION_TIMEOUT", true);
            JsonNode data = request("GET", path + "&page=" + page + "&page_size=100", null, Duration.ofNanos(remaining));
            JsonNode rows = field == null ? data : data.path(field);
            if (!rows.isArray()) throw new RagflowException("INVALID_PAGE_RESPONSE", false);
            for (JsonNode row : rows) {
                if (!seen.add(requiredText(row, "id"))) throw new RagflowException("UNSTABLE_PAGINATION", true);
                result.add(row);
            }
            if (rows.size() < 100) {
                if (data.has("total") && data.path("total").asInt() != result.size())
                    throw new RagflowException("INCOMPLETE_PAGINATION", true);
                return result;
            }
        }
        throw new RagflowException("PAGINATION_LIMIT", false);
    }

    private String uniqueId(List<JsonNode> values, String name) {
        List<JsonNode> matches = values.stream().filter(v -> name.equals(v.path("name").asText())).toList();
        if (matches.size() > 1) throw new RagflowException("AMBIGUOUS_REMOTE_OBJECT", false);
        return matches.isEmpty() ? null : requiredText(matches.get(0), "id");
    }

    private JsonNode request(String method, String path, Object value, Duration timeout) {
        try {
            return send(method, path, value == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(value)), "application/json", timeout);
        } catch (IOException e) {
            throw new RagflowException("INVALID_REQUEST", false);
        }
    }

    private JsonNode send(String method, String path, HttpRequest.BodyPublisher body, String contentType, Duration timeout) {
        if (properties.getApiKey().isBlank()) throw new RagflowException("RAGFLOW_NOT_CONFIGURED", false);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(properties.getBaseUrl().replaceAll("/+$", "") + "/api/v1" + path))
                    .timeout(timeout).header("Authorization", "Bearer " + properties.getApiKey())
                    .header("Content-Type", contentType).method(method, body).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new RagflowException("HTTP_" + response.statusCode(), response.statusCode() == 429 || response.statusCode() >= 500);
            JsonNode envelope = json.readTree(response.body());
            if (envelope == null || !envelope.path("code").isIntegralNumber())
                throw new RagflowException("INVALID_ENVELOPE", false);
            int code = envelope.path("code").asInt();
            if (code != 0) throw new RagflowException("BUSINESS_" + code, code == 105 || code == 106 || code == 500);
            return envelope.path("data");
        } catch (HttpTimeoutException e) {
            throw new RagflowException("TIMEOUT", true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RagflowException("CANCELLED", false);
        } catch (IOException e) {
            throw new RagflowException("CONNECTION_OR_RESPONSE_ERROR", true);
        } catch (IllegalArgumentException e) {
            throw new RagflowException("INVALID_CONFIGURATION", false);
        }
    }

    public static String requiredText(JsonNode node, String key) {
        if (!node.path(key).isTextual() || node.path(key).asText().isBlank())
            throw new RagflowException("MISSING_" + key.toUpperCase(), false);
        return node.path(key).asText();
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    private static String segment(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.-]*")) throw new RagflowException("INVALID_REMOTE_ID", false);
        return value;
    }
}
