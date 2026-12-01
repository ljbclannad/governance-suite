package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

/** 独立的外部系统故障控制面；只改变 HTTP 替身，不访问应用或数据库。 */
final class RagflowCrashControl implements AutoCloseable {
    private final ObjectMapper json = new ObjectMapper();
    private final String token = UUID.randomUUID().toString();
    private final Map<String, Map<String, Integer>> calls = new LinkedHashMap<>();
    private final Map<String, Boolean> visibility = new ConcurrentHashMap<>();
    private final RagflowHttpFixture remote;
    private final HttpServer server;
    private Barrier barrier;

    RagflowCrashControl() throws IOException {
        remote = new RagflowHttpFixture(this);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/control", this::control);
        server.createContext("/status", this::status);
        server.start();
    }

    String baseUrl() { return remote.baseUrl(); }
    String controlUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/control"; }
    String statusUrl() { return "http://127.0.0.1:" + server.getAddress().getPort() + "/status"; }
    String token() { return token; }
    boolean documentsVisible(String kbId) { return visibility.getOrDefault(kbId, true); }

    void accepted(String stage, String kbId, String remoteId) {
        Barrier accepted = null;
        synchronized (this) {
            Map<String, Integer> count = calls.computeIfAbsent(kbId, ignored -> new LinkedHashMap<>());
            count.merge(stage, 1, Integer::sum);
            if (barrier != null && !barrier.hit && !barrier.released && barrier.stage.equals(stage)
                    && (barrier.expectedKbId.isEmpty() || barrier.expectedKbId.equals(kbId))) {
                barrier.hit = true;
                barrier.kbId = kbId;
                barrier.remoteId = remoteId;
                accepted = barrier;
            }
        }
        if (accepted != null) {
            try { accepted.release.await(); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
    }

    private void control(HttpExchange exchange) throws IOException {
        try {
            if (!authorize(exchange)) return;
            if (!"POST".equals(exchange.getRequestMethod())) { reply(exchange, 405, Map.of("success", false)); return; }
            JsonNode request = json.readTree(exchange.getRequestBody().readNBytes(4096));
            if (request == null) throw new IllegalArgumentException("控制请求为空");
            switch (request.path("action").asText()) {
                case "arm" -> arm(request.path("stage").asText(), request.path("kbId").asText(""));
                case "release" -> release();
                case "visibility" -> {
                    String kb = request.path("kbId").asText();
                    if (kb.isBlank() || !request.path("documentsVisible").isBoolean())
                        throw new IllegalArgumentException("可见性参数无效");
                    visibility.put(kb, request.path("documentsVisible").asBoolean());
                }
                default -> throw new IllegalArgumentException("未知控制动作");
            }
            reply(exchange, 200, Map.of("success", true));
        } catch (IllegalArgumentException error) {
            reply(exchange, 400, Map.of("success", false, "message", error.getMessage()));
        } finally { exchange.close(); }
    }

    private synchronized void arm(String stage, String kbId) {
        if (!List.of("CREATE", "UPLOAD", "PARSE").contains(stage)) throw new IllegalArgumentException("关卡阶段无效");
        if (barrier != null && !barrier.released) throw new IllegalArgumentException("必须先释放已有的关卡");
        barrier = new Barrier(stage, kbId);
    }

    private synchronized void release() {
        if (barrier == null) return;
        barrier.released = true;
        barrier.release.countDown();
    }

    private void status(HttpExchange exchange) throws IOException {
        try {
            if (!authorize(exchange)) return;
            if (!"GET".equals(exchange.getRequestMethod())) { reply(exchange, 405, Map.of("success", false)); return; }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            synchronized (this) {
                body.put("barrier", barrier == null ? null : Map.of("stage", barrier.stage, "kbId", barrier.kbId,
                        "remoteId", barrier.remoteId, "hit", barrier.hit, "released", barrier.released));
                Map<String, Object> datasets = new LinkedHashMap<>();
                calls.forEach((kbId, count) -> datasets.put(kbId, Map.of(
                        "datasetCount", remote.datasetCount(kbId), "documentCount", remote.documentCount(kbId),
                        "createCalls", count.getOrDefault("CREATE", 0), "uploadCalls", count.getOrDefault("UPLOAD", 0),
                        "parseCalls", count.getOrDefault("PARSE", 0))));
                body.put("datasets", datasets);
            }
            reply(exchange, 200, body);
        } finally { exchange.close(); }
    }

    private boolean authorize(HttpExchange exchange) throws IOException {
        if (token.equals(exchange.getRequestHeaders().getFirst("X-Fixture-Control-Token"))) return true;
        reply(exchange, 401, Map.of("success", false));
        return false;
    }

    private void reply(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = json.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override public void close() {
        release(); server.stop(0); remote.close();
    }

    private static final class Barrier {
        final String stage;
        final String expectedKbId;
        final CountDownLatch release = new CountDownLatch(1);
        String kbId = "";
        String remoteId = "";
        boolean hit;
        boolean released;
        Barrier(String stage, String expectedKbId) { this.stage = stage; this.expectedKbId = expectedKbId; }
    }
}
