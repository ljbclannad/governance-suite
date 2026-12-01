package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 公开 MVC 接口 → 真实 Service/Mapper/事务 → 全新 MySQL；仅远端 RAGFlow 使用 HTTP 替身。
 * 数据库由统一验收入口初始化，本测试不执行建表、清表或修改任务状态的 SQL。
 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.cloud.nacos.discovery.enabled=false", "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.bootstrap.enabled=false", "spring.cloud.discovery.enabled=false",
        "knowledge-base.ragflow.worker-enabled=false", "management.health.redis.enabled=false",
        "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
        "knowledge-base.service-token=synthetic-service-token"
})
@AutoConfigureMockMvc
class RagflowMySqlAcceptanceTest {
    private static RagflowHttpFixture remote;
    private static Path artifacts;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry properties) throws Exception {
        String url = System.getenv("AI_TEST_MYSQL_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:\\d+/governance(?:\\?.*)?"))
            throw new IllegalStateException("验收只接受显式指定的 127.0.0.1 临时 MySQL");
        remote = new RagflowHttpFixture();
        artifacts = Files.createTempDirectory("kb-mysql-acceptance-");
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.username", () -> System.getenv("AI_TEST_MYSQL_USERNAME"));
        properties.add("spring.datasource.password", () -> System.getenv("AI_TEST_MYSQL_PASSWORD"));
        properties.add("knowledge-base.ragflow.base-url", remote::baseUrl);
        properties.add("knowledge-base.ragflow.api-key", () -> "synthetic-key");
        properties.add("knowledge-base.ragflow.embedding-model", () -> "synthetic-embedding");
        properties.add("knowledge-base.ragflow.rerank-model", () -> "synthetic-reranker");
        properties.add("knowledge-base.ragflow.search-timeout", () -> "250ms");
        properties.add("knowledge-base.ragflow.sync-timeout", () -> "250ms");
        properties.add("knowledge-base.storage.upload-path", () -> artifacts.resolve("uploads").toString());
        properties.add("knowledge-base.audit.storage-root", () -> artifacts.resolve("audit").toString());
    }

    @AfterAll static void closeRemote() {
        if (remote != null) remote.close();
    }

    @Test void acceptedDocumentBecomesSearchableOnlyAfterParsingAndReviewAndCanBeRevoked() throws Exception {
        String requestKey = UUID.randomUUID().toString();
        String kb = create(requestKey);
        assertEquals(kb, create(requestKey), "重复建库必须返回同一业务身份");
        RagflowSyncWorker worker = restartedWorker();
        worker.poll();
        assertEquals("READY", body(get("/api/kb/" + kb)).path("data").path("syncStatus").asText());

        byte[] original = ("合成验收资料：这段内容仅用于验证知识发布流程，不是医疗建议。" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        String doc = upload(kb, original);
        assertEquals(doc, upload(kb, original), "重复上传必须复用文档身份");
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());
        awaitDocument(worker, kb, doc, state -> "READY".equals(state.path("status").asText()));
        assertEquals("pending", document(kb, doc).path("reviewStatus").asText());
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());

        approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved", "reviewer", "合成审核员"));
        JsonNode evidence = search(kb);
        assertEquals("HIT", evidence.path("retrievalStatus").asText());
        assertEquals(doc, evidence.path("results").get(0).path("docId").asText());
        assertEquals(new String(original, StandardCharsets.UTF_8), evidence.path("results").get(0).path("content").asText());
        assertEquals(1, body(get("/api/kb/" + kb)).path("data").path("documentCount").asInt());
        assertEquals(1, body(get("/api/kb/" + kb + "/documents/" + doc + "/parse-result")).path("data").path("indexRevision").asInt());

        body(post("/api/kb/" + kb + "/documents/" + doc + "/archive"));
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());
        body(post("/api/kb/" + kb + "/documents/" + doc + "/activate"));
        assertEquals("HIT", search(kb).path("retrievalStatus").asText());
        body(post("/api/kb/" + kb + "/documents/" + doc + "/governance/invalidate")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("expectedRevision", 1, "invalidReason", "合成撤销"))));
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());
        assertFalse(body(post("/api/kb/" + kb + "/documents/" + doc + "/activate")).path("success").asBoolean());

        body(delete("/api/kb/" + kb + "/documents/" + doc));
        body(delete("/api/kb/" + kb + "/documents/" + doc));
        worker.poll();
        assertEquals("DELETED", document(kb, doc).path("status").asText());
        assertTrue(allJobsDone(kb));
        body(delete("/api/kb/" + kb)); worker.poll();
        assertTrue(allJobsDone(kb));
        assertEquals("NOT_FOUND", search(kb).path("retrievalStatus").asText());
    }

    @Test void uploadTimeoutRecoversFromPersistedJobWithoutRepeatingTheRemoteUpload() throws Exception {
        String kb = create(UUID.randomUUID().toString());
        RagflowSyncWorker worker = restartedWorker();
        worker.poll();
        byte[] original = ("合成超时恢复资料" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        String doc = upload(kb, original);
        remote.loseNextUploadResponse = true;
        worker.poll();
        JsonNode failed = ingestJob(kb);
        assertEquals("ATTENTION", failed.path("status").asText());
        assertEquals("TIMEOUT", failed.path("errorCode").asText());
        assertEquals("UPLOAD_SENT", failed.path("phase").asText());

        // 丢弃 worker、store 和 HTTP client，在同一持久化库上重建后台运行时。
        RagflowSyncWorker recovered = restartedWorker();
        assertTrue(body(post("/api/kb/" + kb + "/sync-jobs/" + failed.path("id").asLong() + "/retry"))
                .path("success").asBoolean());
        awaitDocument(recovered, kb, doc, state -> "READY".equals(state.path("status").asText()));
        assertEquals(doc, upload(kb, original));
        assertTrue(approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved", "reviewer", "合成审核员"))
                .path("success").asBoolean());
        assertEquals("HIT", search(kb).path("retrievalStatus").asText());
        assertEquals(1, remote.documentCount(kb), "超时重试应找到远端已接收的文档，不能再次上传");
        body(delete("/api/kb/" + kb)); recovered.poll();
        assertTrue(allJobsDone(kb));
    }

    private JsonNode ingestJob(String kb) throws Exception {
        for (JsonNode job : body(get("/api/kb/" + kb + "/sync-jobs")).path("data"))
            if ("INGEST".equals(job.path("operation").asText())) return job;
        throw new AssertionError("未找到文档同步任务");
    }

    @Test void invalidGovernanceDateRollsBackReviewAndReprocessingRejectsStaleApproval() throws Exception {
        String kb = create(UUID.randomUUID().toString());
        RagflowSyncWorker worker = restartedWorker(); worker.poll();
        String doc = upload(kb, ("合成事务回滚资料" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        awaitDocument(worker, kb, doc, state -> "READY".equals(state.path("status").asText()));

        JsonNode rejected = approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved",
                "reviewer", "合成审核员", "publishDate", "2026-02-30"));
        assertFalse(rejected.path("success").asBoolean());
        assertEquals("pending", document(kb, doc).path("reviewStatus").asText(), "后置日期校验失败必须回滚先前审核状态写入");
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());
        assertTrue(approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved", "reviewer", "合成审核员"))
                .path("success").asBoolean());
        assertEquals("HIT", search(kb).path("retrievalStatus").asText());

        assertTrue(body(post("/api/kb/" + kb + "/documents/" + doc + "/reprocess")).path("success").asBoolean());
        assertEquals(2, document(kb, doc).path("revision").asInt());
        assertFalse(approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved", "reviewer", "合成审核员"))
                .path("success").asBoolean());
        awaitDocument(worker, kb, doc, state -> "READY".equals(state.path("status").asText()));
        assertEquals("NO_PUBLISHED_EVIDENCE", search(kb).path("retrievalStatus").asText());
        assertTrue(approve(kb, doc, Map.of("expectedRevision", 2, "reviewStatus", "approved", "reviewer", "合成审核员"))
                .path("success").asBoolean());
        assertEquals("HIT", search(kb).path("retrievalStatus").asText());
        body(delete("/api/kb/" + kb)); worker.poll();
        assertTrue(allJobsDone(kb));
    }

    @Test void remoteSearchTimeoutIsUnavailableAndSubsequentRequestRecovers() throws Exception {
        String kb = create(UUID.randomUUID().toString());
        RagflowSyncWorker worker = restartedWorker(); worker.poll();
        String doc = upload(kb, ("合成检索超时资料" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8));
        awaitDocument(worker, kb, doc, state -> "READY".equals(state.path("status").asText()));
        assertTrue(approve(kb, doc, Map.of("expectedRevision", 1, "reviewStatus", "approved", "reviewer", "合成审核员"))
                .path("success").asBoolean());
        remote.timeoutRetrieval = true;
        try {
            JsonNode unavailable = search(kb);
            assertFalse(unavailable.path("success").asBoolean());
            assertEquals("UNAVAILABLE", unavailable.path("retrievalStatus").asText());
            assertEquals("TIMEOUT", unavailable.path("degradedReason").asText());
            assertTrue(unavailable.path("results").isEmpty());
        } finally {
            remote.timeoutRetrieval = false;
        }
        assertEquals("HIT", search(kb).path("retrievalStatus").asText());
        body(delete("/api/kb/" + kb)); worker.poll();
        assertTrue(allJobsDone(kb));
    }

    private String create(String key) throws Exception {
        JsonNode result = body(post("/api/kb").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("requestKey", key, "name", "合成验收知识库", "description", "隔离 MySQL 验收"))));
        assertTrue(result.path("success").asBoolean(), result.toString());
        return result.path("data").path("kbId").asText();
    }

    private String upload(String kb, byte[] content) throws Exception {
        JsonNode result = body(multipart("/api/kb/" + kb + "/documents")
                .file(new MockMultipartFile("file", "synthetic.txt", "text/plain", content))
                .param("title", "合成验收资料").param("tags", "doc_type:指南,source_type:guideline,population:成人")
                .param("businessDomain", "medical").param("source", "synthetic")
                .param("applicableScope", "patient_education,doctor_assistant").param("trustLevel", "HIGH"));
        assertTrue(result.path("success").asBoolean(), result.toString());
        return result.path("data").path("docId").asText();
    }

    private JsonNode approve(String kb, String doc, Map<String, Object> request) throws Exception {
        return body(post("/api/kb/" + kb + "/documents/" + doc + "/governance/review")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)));
    }

    private JsonNode document(String kb, String doc) throws Exception {
        return body(get("/api/kb/" + kb + "/documents/" + doc)).path("data");
    }

    private JsonNode search(String kb) throws Exception {
        return body(post("/api/kb/" + kb + "/search").contentType(MediaType.APPLICATION_JSON)
                .content("{\"query\":\"合成验收资料\",\"retrievalProfile\":\"patient_education\",\"rerank\":true}"))
                .path("data");
    }

    private JsonNode body(MockHttpServletRequestBuilder request) throws Exception {
        return json.readTree(mvc.perform(request.header("X-KB-Service-Token", "synthetic-service-token"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private RagflowSyncWorker restartedWorker() {
        RagflowProperties properties = new RagflowProperties();
        properties.setBaseUrl(remote.baseUrl()); properties.setApiKey("synthetic-key");
        properties.setEmbeddingModel("synthetic-embedding"); properties.setSyncTimeout(Duration.ofMillis(250));
        properties.setMaxAttempts(1);
        return new RagflowSyncWorker(new RagflowStore(jdbc, transactions), new RagflowClient(properties, json), properties);
    }

    private void awaitDocument(RagflowSyncWorker worker, String kb, String doc, Predicate<JsonNode> expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        JsonNode observed;
        do {
            worker.poll(); observed = document(kb, doc);
            if (expected.test(observed)) return;
            Thread.sleep(250);
        } while (System.nanoTime() < deadline);
        fail("文档未达到预期状态：" + observed);
    }

    private boolean allJobsDone(String kb) throws Exception {
        for (JsonNode job : body(get("/api/kb/" + kb + "/sync-jobs")).path("data"))
            if (!"DONE".equals(job.path("status").asText())) return false;
        return true;
    }
}
