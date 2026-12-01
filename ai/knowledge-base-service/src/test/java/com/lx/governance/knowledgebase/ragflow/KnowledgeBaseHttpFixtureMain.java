package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.KnowledgeBaseServiceApplication;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** 仅供隔离验收：启动真实知识库应用，所有业务准备均走真实 HTTP；控制端只操纵外部替身。 */
public final class KnowledgeBaseHttpFixtureMain {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String serviceToken = UUID.randomUUID().toString();
    private final String controlToken = UUID.randomUUID().toString();
    private String baseUrl;

    public static void main(String[] args) throws Exception {
        new KnowledgeBaseHttpFixtureMain().run();
    }

    private void run() throws Exception {
        String mysql = System.getenv("AI_TEST_MYSQL_URL");
        if (!"true".equals(System.getenv("AI_TEST_MYSQL_ENABLED")) || mysql == null
                || !mysql.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?"))
            throw new IllegalStateException("fixture 只允许显式启用的本机隔离 MySQL");
        Path ready = Path.of(requiredEnvironment("AI_TEST_KB_FIXTURE_READY_FILE")).toAbsolutePath();
        Path storage = Files.createTempDirectory("kb-http-fixture-");
        try (RagflowHttpFixture ragflow = new RagflowHttpFixture();
             var application = new SpringApplicationBuilder(KnowledgeBaseServiceApplication.class)
                     .registerShutdownHook(true)
                     .run("--server.address=127.0.0.1", "--server.port=0", "--server.shutdown=graceful",
                             "--spring.lifecycle.timeout-per-shutdown-phase=5s",
                             "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                             "--spring.cloud.nacos.discovery.enabled=false", "--spring.cloud.discovery.enabled=false",
                             "--spring.datasource.url=" + mysql,
                             "--spring.datasource.username=" + requiredEnvironment("AI_TEST_MYSQL_USERNAME"),
                             "--spring.datasource.password=" + requiredEnvironment("AI_TEST_MYSQL_PASSWORD"),
                             "--spring.datasource.hikari.minimum-idle=1",
                             "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1",
                             "--management.health.redis.enabled=false", "--management.tracing.sampling.probability=0",
                             "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                             "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                             "--knowledge-base.service-token=" + serviceToken,
                             "--knowledge-base.storage.base-path=" + storage,
                             "--knowledge-base.audit.storage-root=" + storage.resolve("audit"),
                             "--knowledge-base.ragflow.base-url=" + ragflow.baseUrl(),
                             "--knowledge-base.ragflow.api-key=synthetic-key",
                             "--knowledge-base.ragflow.embedding-model=synthetic-embedding",
                             "--knowledge-base.ragflow.rerank-model=synthetic-reranker",
                             "--knowledge-base.ragflow.search-timeout=200ms",
                             "--knowledge-base.ragflow.worker-enabled=false")) {
            baseUrl = "http://127.0.0.1:" + ((ServletWebServerApplicationContext) application).getWebServer().getPort();
            RagflowProperties properties = new RagflowProperties();
            properties.setBaseUrl(ragflow.baseUrl()); properties.setApiKey("synthetic-key");
            properties.setEmbeddingModel("synthetic-embedding"); properties.setSyncTimeout(Duration.ofSeconds(3));
            RagflowSyncWorker worker = new RagflowSyncWorker(application.getBean(RagflowStore.class),
                    new RagflowClient(properties, json), properties);
            Map<String, Object> datasets = new LinkedHashMap<>();
            datasets.put("patient", prepare("PATIENT", worker));
            datasets.put("doctor", prepare("DOCTOR", worker));
            HttpServer control = controlServer(ragflow);
            Thread shutdown = new Thread(() -> { control.stop(0); ragflow.close(); }, "kb-fixture-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            try {
                Map<String, Object> metadata = Map.of("schemaVersion", 1, "baseUrl", baseUrl,
                        "controlUrl", "http://127.0.0.1:" + control.getAddress().getPort() + "/control",
                        "serviceToken", serviceToken, "controlToken", controlToken, "datasets", datasets);
                Path partial = ready.resolveSibling(ready.getFileName() + ".partial-" + UUID.randomUUID());
                Files.createFile(partial, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                Files.writeString(partial, json.writeValueAsString(metadata), StandardCharsets.UTF_8);
                Files.move(partial, ready, StandardCopyOption.ATOMIC_MOVE);
                System.out.println("知识库 HTTP fixture 已就绪，等待 stop 或标准输入 EOF。");
                BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                String line;
                while ((line = input.readLine()) != null && !"stop".equals(line.trim())) { /* 忽略未知控制行。 */ }
            } finally {
                control.stop(0);
                Runtime.getRuntime().removeShutdownHook(shutdown);
            }
        }
    }

    private Map<String, Object> prepare(String purpose, RagflowSyncWorker worker) throws Exception {
        String title = "合成跨服务验收资料 " + purpose;
        String content = "SYNTHETIC_KB_" + purpose + "_EVIDENCE：仅供自动化验收的合成高血压知识材料，不是医疗建议。";
        JsonNode created = call("POST", "/api/kb", Map.of("requestKey", UUID.randomUUID().toString(),
                "name", title, "description", "隔离环境合成材料"));
        String kb = created.path("data").path("kbId").asText();
        worker.poll();
        if (!"READY".equals(call("GET", "/api/kb/" + kb, null).path("data").path("syncStatus").asText()))
            throw new IllegalStateException("合成知识库未就绪");
        String boundary = "fixture-" + UUID.randomUUID();
        StringBuilder multipart = new StringBuilder();
        Map<String, String> fields = Map.of("title", title, "tags", "doc_type:指南,source_type:guideline,population:成人",
                "businessDomain", "medical", "source", "合成验收来源", "trustLevel", "HIGH",
                "applicableScope", "patient_education,doctor_assistant");
        fields.forEach((name, value) -> multipart.append("--").append(boundary)
                .append("\r\nContent-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                .append(value).append("\r\n"));
        multipart.append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=\"file\"; filename=\"synthetic.txt\"")
                .append("\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n").append(content)
                .append("\r\n--").append(boundary).append("--\r\n");
        JsonNode uploaded = send(HttpRequest.newBuilder(URI.create(baseUrl + "/api/kb/" + kb + "/documents"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(multipart.toString())));
        String doc = uploaded.path("data").path("docId").asText();
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            worker.poll();
            JsonNode state = call("GET", "/api/kb/" + kb + "/documents/" + doc, null).path("data");
            if ("READY".equals(state.path("status").asText()) && "pending".equals(state.path("reviewStatus").asText()))
                return Map.of("kbId", kb, "docId", doc, "revision", 1, "title", title, "content", content);
            Thread.sleep(250);
        }
        throw new IllegalStateException("合成文档解析未就绪");
    }

    private JsonNode call(String method, String path, Object body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path));
        if (body == null) request.method(method, HttpRequest.BodyPublishers.noBody());
        else request.header("Content-Type", "application/json").method(method,
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return send(request);
    }

    private JsonNode send(HttpRequest.Builder request) throws Exception {
        HttpResponse<String> response = http.send(request.header("X-KB-Service-Token", serviceToken)
                .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
        JsonNode result = json.readTree(response.body());
        if (response.statusCode() != 200 || !result.path("success").asBoolean())
            throw new IllegalStateException("合成业务准备失败：status=" + response.statusCode() + ", code=" + result.path("code").asText());
        return result;
    }

    private HttpServer controlServer(RagflowHttpFixture ragflow) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/control", exchange -> {
            int status = 200;
            try {
                if (!controlToken.equals(exchange.getRequestHeaders().getFirst("X-Fixture-Control-Token"))) status = 401;
                else if (!"POST".equals(exchange.getRequestMethod())) status = 405;
                else {
                    String mode = json.readTree(exchange.getRequestBody().readNBytes(2048)).path("retrievalMode").asText();
                    if (!List.of("normal", "timeout", "unauthorized").contains(mode)) status = 400;
                    else { ragflow.timeoutRetrieval = "timeout".equals(mode); ragflow.unauthorizedRetrieval = "unauthorized".equals(mode); }
                }
            } catch (Exception error) { status = 400; }
            byte[] response = json.writeValueAsBytes(Map.of("success", status == 200));
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response); exchange.close();
        });
        server.start();
        return server;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少验收环境变量：" + name);
        return value;
    }
}
