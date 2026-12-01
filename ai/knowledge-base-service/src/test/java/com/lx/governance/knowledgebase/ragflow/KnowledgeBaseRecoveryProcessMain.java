package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.KnowledgeBaseServiceApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** 启动真实应用及定时 worker；强停和重启由外部 runner 控制，不提供生产测试钩子。 */
public final class KnowledgeBaseRecoveryProcessMain {
    public static void main(String[] args) throws Exception {
        String mysql = RecoveryProcessSupport.environment("AI_TEST_MYSQL_URL");
        if (!"true".equals(System.getenv("AI_TEST_MYSQL_ENABLED"))
                || !mysql.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?"))
            throw new IllegalStateException("恢复验收只接受显式启用的本机隔离 MySQL");
        JsonNode fixture = new ObjectMapper().readTree(Files.readString(
                Path.of(RecoveryProcessSupport.environment("AI_TEST_RAGFLOW_CRASH_FILE"))));
        String ragflowUrl = fixture.path("baseUrl").asText();
        if (fixture.path("schemaVersion").asInt() != 1 || !ragflowUrl.matches("http://127\\.0\\.0\\.1:[0-9]+"))
            throw new IllegalStateException("RAGFlow 替身协议或本机地址无效");
        Path storage = Path.of(RecoveryProcessSupport.environment("AI_TEST_KB_RECOVERY_STORAGE_PATH")).toAbsolutePath();
        if (!Files.isDirectory(storage)) throw new IllegalStateException("原件目录必须由统一入口创建并跨重启保留");
        try (var application = new SpringApplicationBuilder(KnowledgeBaseServiceApplication.class)
                .registerShutdownHook(true)
                .run("--server.address=127.0.0.1", "--server.port=0", "--server.shutdown=graceful",
                        "--spring.lifecycle.timeout-per-shutdown-phase=5s",
                        "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                        "--spring.cloud.nacos.discovery.enabled=false", "--spring.cloud.discovery.enabled=false",
                        "--spring.datasource.url=" + mysql,
                        "--spring.datasource.username=" + RecoveryProcessSupport.environment("AI_TEST_MYSQL_USERNAME"),
                        "--spring.datasource.password=" + RecoveryProcessSupport.environment("AI_TEST_MYSQL_PASSWORD"),
                        "--spring.datasource.hikari.minimum-idle=1",
                        "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1",
                        "--management.health.redis.enabled=false", "--management.tracing.sampling.probability=0",
                        "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                        "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                        "--knowledge-base.service-token=" + RecoveryProcessSupport.environment("KB_SERVICE_TOKEN"),
                        "--knowledge-base.storage.base-path=" + storage,
                        "--knowledge-base.audit.storage-root=" + storage.resolve("audit"),
                        "--knowledge-base.ragflow.base-url=" + ragflowUrl,
                        "--knowledge-base.ragflow.api-key=" + fixture.path("apiKey").asText(),
                        "--knowledge-base.ragflow.embedding-model=synthetic-embedding",
                        "--knowledge-base.ragflow.rerank-model=synthetic-reranker",
                        "--knowledge-base.ragflow.sync-timeout=60s",
                        "--knowledge-base.ragflow.worker-enabled=true",
                        "--knowledge-base.ragflow.poll-interval-ms=200")) {
            int port = ((ServletWebServerApplicationContext) application).getWebServer().getPort();
            RecoveryProcessSupport.ready("AI_TEST_KB_RECOVERY_READY_FILE", Map.of("schemaVersion", 1,
                    "baseUrl", "http://127.0.0.1:" + port, "pid", ProcessHandle.current().pid(),
                    "storagePath", storage.toString()));
            System.out.println("知识库恢复验收应用已就绪，真实定时 worker 已启用。");
            RecoveryProcessSupport.awaitStop();
        }
    }
}
