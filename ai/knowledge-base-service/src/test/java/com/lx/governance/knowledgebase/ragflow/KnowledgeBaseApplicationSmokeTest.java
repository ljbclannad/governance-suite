package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.knowledgebase.KnowledgeBaseServiceApplication;
import com.zaxxer.hikari.HikariDataSource;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import static org.junit.jupiter.api.Assertions.*;

/** 全量启动实际应用，通过真实 HTTP 观察就绪与数据库健康，并验证关闭释放资源。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
class KnowledgeBaseApplicationSmokeTest {
    @Test
    void applicationBindsConfigurationServesHealthAndClosesResources() throws Exception {
        Set<Thread> priorThreads = Thread.getAllStackTraces().keySet();
        String url = System.getenv("AI_TEST_MYSQL_URL");
        assertNotNull(url);
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?"),
                "启动冒烟仅使用统一入口创建的本机隔离 MySQL");
        AtomicBoolean ready = new AtomicBoolean();
        int port;
        HikariDataSource dataSource;
        try (RagflowHttpFixture ragflow = new RagflowHttpFixture()) {
            var storage = Files.createTempDirectory("kb-application-smoke-");
            try (var application = new SpringApplicationBuilder(KnowledgeBaseServiceApplication.class)
                    .registerShutdownHook(false)
                    .listeners(event -> { if (event instanceof ApplicationReadyEvent) ready.set(true); })
                    .run("--server.address=127.0.0.1", "--server.port=0", "--server.shutdown=graceful",
                            "--spring.main.lazy-initialization=false", "--spring.main.allow-circular-references=false",
                            "--spring.lifecycle.timeout-per-shutdown-phase=5s",
                            "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                            "--spring.cloud.nacos.discovery.enabled=false", "--spring.cloud.discovery.enabled=false",
                            "--spring.datasource.url=" + url,
                            "--spring.datasource.username=" + System.getenv("AI_TEST_MYSQL_USERNAME"),
                            "--spring.datasource.password=" + System.getenv("AI_TEST_MYSQL_PASSWORD"),
                            "--spring.datasource.hikari.minimum-idle=1",
                            "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1",
                            "--management.health.redis.enabled=false",
                            "--management.health.db.enabled=true", "--management.tracing.sampling.probability=0",
                            "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                            "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                            "--management.endpoint.health.show-details=always",
                            "--knowledge-base.storage.base-path=" + storage,
                            "--knowledge-base.ragflow.base-url=" + ragflow.baseUrl(),
                            "--knowledge-base.ragflow.api-key=synthetic-key",
                            "--knowledge-base.ragflow.embedding-model=synthetic-embedding",
                            "--knowledge-base.ragflow.search-timeout=750ms",
                            "--knowledge-base.ragflow.worker-enabled=false")) {
                assertTrue(ready.get(), "应用必须完成启动并发送就绪事件");
                port = ((ServletWebServerApplicationContext) application).getWebServer().getPort();
                var configuration = application.getBean(RagflowProperties.class);
                assertEquals(ragflow.baseUrl(), configuration.getBaseUrl());
                assertEquals(Duration.ofMillis(750), configuration.getSearchTimeout());
                assertFalse(configuration.isWorkerEnabled());
                dataSource = application.getBean(HikariDataSource.class);
                HttpResponse<String> response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
                        .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                                        .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode(), response.body());
                JsonNode health = new ObjectMapper().readTree(response.body());
                assertEquals("UP", health.path("status").asText());
                assertEquals("UP", health.path("components").path("db").path("status").asText());
                assertEquals("MySQL", health.path("components").path("db").path("details").path("database").asText());
            }
        }
        assertTrue(dataSource.isClosed(), "关闭上下文必须释放连接池");
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (hasNewTraceWorker(priorThreads) && System.nanoTime() < deadline) Thread.sleep(50);
        assertFalse(hasNewTraceWorker(priorThreads), "关闭上下文后追踪工作线程必须退出");
        try (ServerSocket released = new ServerSocket()) {
            released.setReuseAddress(true);
            released.bind(new InetSocketAddress("127.0.0.1", port));
        }
    }

    private boolean hasNewTraceWorker(Set<Thread> priorThreads) {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(thread ->
                thread.isAlive() && !priorThreads.contains(thread)
                        && thread.getName().startsWith("BatchSpanProcessor_WorkerThread"));
    }
}
