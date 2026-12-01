package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** 有状态的外部 HTTP 替身：只模拟 RAGFlow 边界，不替换应用内部 Bean 或数据库。 */
final class RagflowHttpFixture implements AutoCloseable {
    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Dataset> datasets = new ConcurrentHashMap<>();
    private final AtomicInteger sequence = new AtomicInteger();
    private final String runId = UUID.randomUUID().toString();
    private final ExecutorService requests = Executors.newCachedThreadPool();
    private final HttpServer server;
    private final RagflowCrashControl crash;
    volatile boolean loseNextUploadResponse;
    volatile boolean timeoutRetrieval;
    volatile boolean unauthorizedRetrieval;

    RagflowHttpFixture() throws IOException {
        this(null);
    }

    RagflowHttpFixture(RagflowCrashControl crash) throws IOException {
        this.crash = crash;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(requests);
        server.createContext("/api/v1", this::handle);
        server.start();
    }

    String baseUrl() { return "http://127.0.0.1:" + server.getAddress().getPort(); }

    int documentCount(String datasetName) {
        return datasets.values().stream().filter(d -> datasetName.equals(d.name))
                .mapToInt(d -> d.docs.size()).sum();
    }

    long datasetCount(String datasetName) {
        return datasets.values().stream().filter(d -> datasetName.equals(d.name)).count();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"Bearer synthetic-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 401, Map.of("code", 401));
                return;
            }
            String path = exchange.getRequestURI().getPath().substring("/api/v1".length());
            String method = exchange.getRequestMethod();
            String text = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
            Object data;
            if ("/datasets".equals(path)) {
                if ("POST".equals(method)) {
                    String id = "dataset-" + runId + "-" + sequence.incrementAndGet();
                    Dataset dataset = new Dataset(id, json.readTree(text).path("name").asText());
                    datasets.put(id, dataset);
                    if (crash != null) crash.accepted("CREATE", dataset.name, id);
                    data = dataset.info();
                } else if ("DELETE".equals(method)) {
                    json.readTree(text).path("ids").forEach(id -> datasets.remove(id.asText()));
                    data = Map.of();
                } else {
                    data = datasets.values().stream().filter(d -> matches(query, "id", d.id)
                            && matches(query, "name", d.name)).map(Dataset::info).toList();
                }
            } else if ("/retrieval".equals(path)) {
                if (unauthorizedRetrieval) { reply(exchange, 401, Map.of("code", 401)); return; }
                if (timeoutRetrieval) pause(650);
                JsonNode body = json.readTree(text);
                List<Map<String, Object>> chunks = new ArrayList<>();
                body.path("dataset_ids").forEach(id -> {
                    Dataset dataset = datasets.get(id.asText());
                    if (dataset != null) body.path("document_ids").forEach(docId -> {
                        RemoteDocument document = dataset.docs.get(docId.asText());
                        if (document != null && "COMPLETED".equals(document.run)) chunks.add(document.chunk(dataset.id));
                    });
                });
                data = Map.of("chunks", chunks);
            } else {
                String[] segments = path.substring(1).split("/");
                Dataset dataset = datasets.get(segments[1]);
                if (dataset == null) { reply(exchange, 404, Map.of("code", 404)); return; }
                if (segments.length == 3 && "chunks".equals(segments[2])) {
                    json.readTree(text).path("document_ids").forEach(id -> dataset.docs.get(id.asText()).run = "COMPLETED");
                    if (crash != null) crash.accepted("PARSE", dataset.name,
                            json.readTree(text).path("document_ids").get(0).asText());
                    data = Map.of();
                } else if (segments.length == 5 && "chunks".equals(segments[4])) {
                    RemoteDocument doc = dataset.docs.get(segments[3]);
                    data = Map.of("chunks", List.of(doc.chunk(dataset.id)), "total", 1);
                } else if ("POST".equals(method)) {
                    var filename = Pattern.compile("filename=\"([^\"]+)\"").matcher(text);
                    if (!filename.find()) throw new IllegalArgumentException("缺少 multipart 文件名");
                    int start = text.indexOf("\r\n\r\n") + 4;
                    String content = text.substring(start, text.lastIndexOf("\r\n--"));
                    RemoteDocument doc = new RemoteDocument("remote-doc-" + runId + "-" + sequence.incrementAndGet(), filename.group(1), content);
                    dataset.docs.put(doc.id, doc);
                    if (crash != null) crash.accepted("UPLOAD", dataset.name, doc.id);
                    boolean lose = loseNextUploadResponse;
                    loseNextUploadResponse = false;
                    if (lose) pause(650); // 已持久化远端对象，但调用方先超时。
                    data = List.of(doc.info());
                } else if ("DELETE".equals(method)) {
                    json.readTree(text).path("ids").forEach(id -> dataset.docs.remove(id.asText()));
                    data = Map.of();
                } else {
                    List<Map<String, Object>> docs = dataset.docs.values().stream()
                            .filter(d -> crash == null || crash.documentsVisible(dataset.name))
                            .filter(d -> matches(query, "id", d.id) && matches(query, "keywords", d.name))
                            .map(RemoteDocument::info).toList();
                    data = Map.of("docs", docs, "total", docs.size());
                }
            }
            reply(exchange, 200, Map.of("code", 0, "data", data));
        } catch (RuntimeException error) {
            reply(exchange, 500, Map.of("code", 500));
        } finally {
            exchange.close();
        }
    }

    private void reply(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (IOException ignored) {
            // 超时测试中客户端主动关闭连接；替身中的远端对象仍然存在。
        }
    }

    private static boolean matches(Map<String, String> query, String key, String value) {
        return !query.containsKey(key) || query.get(key).equals(value);
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> query = new LinkedHashMap<>();
        if (raw != null) for (String item : raw.split("&")) {
            String[] pair = item.split("=", 2);
            if (pair.length == 2) query.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return query;
    }

    private static void pause(long millis) {
        try { Thread.sleep(millis); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Override public void close() {
        server.stop(0);
        requests.shutdownNow();
    }

    private static final class Dataset {
        final String id;
        final String name;
        final Map<String, RemoteDocument> docs = new ConcurrentHashMap<>();
        Dataset(String id, String name) { this.id = id; this.name = name; }
        Map<String, Object> info() { return Map.of("id", id, "name", name); }
    }

    private static final class RemoteDocument {
        final String id;
        final String name;
        final String content;
        volatile String run = "UNSTART";
        RemoteDocument(String id, String name, String content) { this.id = id; this.name = name; this.content = content; }
        Map<String, Object> info() { return Map.of("id", id, "name", name, "ingestion_status", run, "chunk_count", "COMPLETED".equals(run) ? 1 : 0); }
        Map<String, Object> chunk(String datasetId) {
            return Map.of("id", "chunk-" + id, "document_id", id, "dataset_id", datasetId,
                    "content", content, "positions", List.of(List.of(1, 1, 2, 3, 4)), "similarity", 0.9);
        }
    }
}
