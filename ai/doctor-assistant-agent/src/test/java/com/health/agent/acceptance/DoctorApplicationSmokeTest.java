package com.health.agent.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import com.health.agent.DoctorAssistantAgentApplication;
import com.health.agent.config.DoctorAgentRuntimeProperties;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

/** 全量医生应用的启动与关闭验收；不调用模型或执行业务任务。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
class DoctorApplicationSmokeTest {
    @Test void applicationStartsBindsConfigurationServesHealthAndReleasesPort() throws Exception {
        Set<Thread> previousWorkers = traceWorkers();
        String url = System.getenv("AI_TEST_DOCTOR_MYSQL_URL");
        assertNotNull(url, "缺少隔离数据库 URL");
        assertTrue(url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/doctor_assistant(?:\\?.*)?"));
        ServletWebServerApplicationContext context = null;
        HikariDataSource dataSource = null;
        int port = -1;
        try {
            context = (ServletWebServerApplicationContext) new SpringApplicationBuilder(DoctorAssistantAgentApplication.class)
                    .run("--server.port=0", "--server.address=127.0.0.1",
                            "--logging.config=classpath:logback-application-smoke.xml",
                            "--spring.main.lazy-initialization=false", "--spring.main.allow-circular-references=false",
                            "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                            "--spring.cloud.nacos.config.import-check.enabled=false", "--spring.cloud.nacos.discovery.enabled=false",
                            "--spring.cloud.discovery.enabled=false", "--spring.cloud.service-registry.auto-registration.enabled=false",
                            "--spring.cloud.nacos.discovery.server-addr=127.0.0.1:1",
                            "--spring.datasource.url=" + url,
                            "--spring.datasource.username=" + System.getenv("AI_TEST_MYSQL_USERNAME"),
                            "--spring.datasource.password=" + System.getenv("AI_TEST_MYSQL_PASSWORD"),
                            "--spring.datasource.hikari.maximum-pool-size=2", "--spring.datasource.hikari.minimum-idle=0",
                            "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1", "--spring.data.redis.password=",
                            "--spring.ai.openai.api-key=smoke-unused-key", "--spring.ai.openai.base-url=http://127.0.0.1:1",
                            "--management.health.redis.enabled=false", "--management.health.db.enabled=true",
                            "--management.endpoint.health.show-details=always",
                            "--management.tracing.sampling.probability=0",
                            "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                            "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                            "--milvus.enabled=false", "--milvus.host=127.0.0.1", "--milvus.port=1", "--vector.init-data=false",
                            "--doctor.agent.knowledge-base.base-url=http://127.0.0.1:1",
                            "--doctor.agent.runtime.max-steps=7");
            port = context.getWebServer().getPort();
            dataSource = context.getBean(HikariDataSource.class);
            assertEquals(7, context.getBean(DoctorAgentRuntimeProperties.class).getMaxSteps());
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
            var response = client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                    .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            var health = new ObjectMapper().readTree(response.body());
            assertEquals("UP", health.path("status").asText());
            assertEquals("UP", health.path("components").path("db").path("status").asText());
        } finally {
            if (context != null) context.close();
        }
        assertFalse(context.isActive());
        assertTrue(dataSource.isClosed(), "应用关闭后数据库连接池必须关闭");
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (traceWorkers().stream().anyMatch(thread -> !previousWorkers.contains(thread)) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertTrue(traceWorkers().stream().allMatch(previousWorkers::contains), "本次应用创建的追踪导出线程应随关闭退出");
        try (var released = new ServerSocket()) {
            released.setReuseAddress(true);
            released.bind(new InetSocketAddress("127.0.0.1", port));
            assertTrue(released.isBound(), "应用关闭后 HTTP 端口必须释放");
        }
    }

    private static Set<Thread> traceWorkers() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.isAlive() && thread.getName().startsWith("BatchSpanProcessor_WorkerThread"))
                .collect(Collectors.toSet());
    }
}
