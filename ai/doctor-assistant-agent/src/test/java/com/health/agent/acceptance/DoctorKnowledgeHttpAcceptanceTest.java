package com.health.agent.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.health.agent.DoctorAssistantAgentApplication;
import com.health.agent.config.KnowledgeBaseSearchProperties;
import com.health.agent.engine.ActionExecutor;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.ActionResult;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import com.lx.governance.agentplatform.model.PlatformToolError;
import com.lx.governance.agentplatform.model.PlatformToolOutput;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 完整医生应用通过真实 HTTP 查询独立知识库应用；内部工具和客户端均保留。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
class DoctorKnowledgeHttpAcceptanceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    @Test
    void knowledgeEvidenceTracksApprovalRevocationAuthenticationAndTimeout() throws Exception {
        String fixturePath = System.getenv("AI_TEST_KB_FIXTURE_FILE");
        assertThat(fixturePath).as("统一入口须提供知识库 fixture 文件").isNotBlank();
        JsonNode fixture = mapper.readTree(Files.readString(Path.of(fixturePath)));
        assertThat(fixture.path("schemaVersion").asInt()).isEqualTo(1);
        String baseUrl = localUrl(fixture.path("baseUrl").asText());
        String controlUrl = localUrl(fixture.path("controlUrl").asText());
        String serviceToken = fixture.path("serviceToken").asText();
        String controlToken = fixture.path("controlToken").asText();
        assertThat(serviceToken).isNotBlank();
        assertThat(controlToken).isNotBlank();
        JsonNode dataset = fixture.path("datasets").path("doctor");
        String kbId = dataset.path("kbId").asText();
        String docId = dataset.path("docId").asText();
        int revision = dataset.path("revision").asInt();
        assertThat(kbId).matches("[a-zA-Z0-9_-]+");
        assertThat(docId).matches("[a-zA-Z0-9_-]+");
        assertThat(revision).isPositive();
        Map<String, Object> properties = properties(baseUrl, kbId, serviceToken);
        String query = "合成指南证据 " + UUID.randomUUID();
        String identity = "http-acceptance-" + UUID.randomUUID();
        ServletWebServerApplicationContext context = null;
        try {
            context = (ServletWebServerApplicationContext) new SpringApplicationBuilder(DoctorAssistantAgentApplication.class)
                    .registerShutdownHook(false)
                    .initializers(application -> application.getEnvironment().getPropertySources()
                            .addFirst(new MapPropertySource("knowledge-http-acceptance", properties)))
                    .run("--logging.config=classpath:logback-application-smoke.xml", "--server.port=0", "--server.address=127.0.0.1",
                            "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                            "--spring.cloud.nacos.config.import-check.enabled=false", "--spring.cloud.nacos.discovery.enabled=false");
            ActionExecutor executor = context.getBean(ActionExecutor.class);
            KnowledgeBaseSearchProperties search = context.getBean(KnowledgeBaseSearchProperties.class);
            ActionDecision action = ActionDecision.builder().toolName("search_medical_knowledge")
                    .input(Map.of("query", query)).reason("合成跨服务验收").build();

            String governance = baseUrl + "/api/kb/" + kbId + "/documents/" + docId + "/governance/";
            post(controlUrl, "X-Fixture-Control-Token", controlToken, Map.of("retrievalMode", "normal"));
            post(governance + "review", "X-KB-Service-Token", serviceToken,
                    Map.of("expectedRevision", revision, "reviewStatus", "pending", "reviewer", "合成审核员"));
            // 同一问题必须重新查询发布状态，不能缓存“无证据”或已撤销证据。
            assertNoEvidence(executor.execute(action, identity, identity, identity));
            ActionDecision education = ActionDecision.builder().toolName("generate_patient_education_points")
                    .input(Map.of("topic", query, "riskLevel", "LOW")).reason("合成患教证据验收").build();
            ActionResult emptyEducation = executor.execute(education, identity, identity, identity);
            assertNoEvidence(emptyEducation);
            JsonNode educationData = mapper.valueToTree(((PlatformToolOutput) emptyEducation.getOutput()).getData());
            assertThat(educationData.path("educationPoints").size()).isPositive();
            assertThat(educationData.path("evidenceSources").size()).isZero();
            post(governance + "review", "X-KB-Service-Token", serviceToken,
                    Map.of("expectedRevision", revision, "reviewStatus", "approved", "reviewer", "合成审核员"));
            assertEvidence(executor.execute(action, identity, identity, identity));
            ActionResult publishedEducation = executor.execute(education, identity, identity, identity);
            assertThat(publishedEducation.isSuccess()).isTrue();
            PlatformToolOutput publishedEducationOutput = (PlatformToolOutput) publishedEducation.getOutput();
            assertThat(publishedEducationOutput.getEvidences()).isNotEmpty();
            assertThat(mapper.valueToTree(publishedEducationOutput.getData()).path("found").asBoolean()).isTrue();

            search.setServiceToken("synthetic-wrong-token");
            try {
                assertUnavailable(executor.execute(action, identity, identity, identity));
            } finally {
                search.setServiceToken(serviceToken);
            }
            assertEvidence(executor.execute(action, identity, identity, identity));

            post(controlUrl, "X-Fixture-Control-Token", controlToken, Map.of("retrievalMode", "unauthorized"));
            try {
                assertUnavailable(executor.execute(action, identity, identity, identity));
            } finally {
                post(controlUrl, "X-Fixture-Control-Token", controlToken, Map.of("retrievalMode", "normal"));
            }
            assertEvidence(executor.execute(action, identity, identity, identity));

            post(controlUrl, "X-Fixture-Control-Token", controlToken, Map.of("retrievalMode", "timeout"));
            try {
                long start = System.nanoTime();
                assertUnavailable(executor.execute(action, identity, identity, identity));
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
            } finally {
                post(controlUrl, "X-Fixture-Control-Token", controlToken, Map.of("retrievalMode", "normal"));
            }
            assertEvidence(executor.execute(action, identity, identity, identity));

            post(governance + "invalidate", "X-KB-Service-Token", serviceToken,
                    Map.of("expectedRevision", revision, "invalidReason", "合成撤销"));
            assertNoEvidence(executor.execute(action, identity, identity, identity));
            assertNoEvidence(executor.execute(education, identity, identity, identity));
        } finally {
            if (context != null) {
                HikariDataSource dataSource = context.getBean(HikariDataSource.class);
                context.close();
                assertThat(dataSource.isClosed()).isTrue();
            }
        }
    }

    private void assertNoEvidence(ActionResult result) {
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getOutput()).isInstanceOf(PlatformToolOutput.class);
        PlatformToolOutput output = (PlatformToolOutput) result.getOutput();
        assertThat(mapper.valueToTree(output.getData()).path("found").asBoolean()).isFalse();
        assertThat(output.getEvidences()).isEmpty();
        assertThat(mapper.valueToTree(output).toString()).doesNotContain("SYNTHETIC_KB_DOCTOR_EVIDENCE");
    }

    private void assertEvidence(ActionResult result) {
        assertThat(result.isSuccess()).as(result.getErrorMessage()).isTrue();
        PlatformToolOutput output = (PlatformToolOutput) result.getOutput();
        assertThat(output.getVisibility()).isEqualTo(PlatformContextVisibility.AGENT_INTERNAL);
        assertThat(output.getEvidences()).isNotEmpty();
        JsonNode rows = mapper.valueToTree(output.getData());
        assertThat(rows.isArray()).isTrue();
        assertThat(rows.toString()).contains("SYNTHETIC_KB_DOCTOR_EVIDENCE");
        assertThat(rows.get(0).path("trustLevel").asText()).isEqualTo("HIGH");
        assertThat(rows.get(0).path("applicableScope").asText()).contains("doctor_assistant");
    }

    private void assertUnavailable(ActionResult result) {
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getOutput()).isInstanceOf(PlatformToolError.class);
        assertThat(result.getErrorMessage()).contains("证据不足");
        assertThat(mapper.valueToTree(result).toString()).doesNotContain("SYNTHETIC_KB_DOCTOR_EVIDENCE");
    }

    private void post(String url, String header, String token, Map<String, Object> body) throws Exception {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(5)).header(header, token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("治理或 fixture 控制请求状态").isEqualTo(200);
        JsonNode result = mapper.readTree(response.body());
        if (result.has("success")) {
            assertThat(result.path("success").asBoolean()).as("治理响应必须确认成功").isTrue();
        }
    }

    private static String localUrl(String url) {
        URI uri = URI.create(url);
        assertThat(uri.getScheme()).isEqualTo("http");
        assertThat(uri.getHost()).isEqualTo("127.0.0.1");
        assertThat(uri.getPort()).isPositive();
        assertThat(uri.getUserInfo()).isNull();
        return url;
    }

    private static Map<String, Object> properties(String kbUrl, String kbId, String token) {
        String url = System.getenv("AI_TEST_DOCTOR_MYSQL_URL");
        assertThat(url).matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/doctor_assistant(?:\\?.*)?");
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.datasource.url", url);
        properties.put("spring.datasource.username", System.getenv("AI_TEST_MYSQL_USERNAME"));
        properties.put("spring.datasource.password", System.getenv("AI_TEST_MYSQL_PASSWORD"));
        properties.put("spring.datasource.hikari.maximum-pool-size", "2");
        properties.put("spring.datasource.hikari.minimum-idle", "0");
        properties.put("spring.main.lazy-initialization", "false");
        properties.put("spring.main.allow-circular-references", "false");
        properties.put("spring.cloud.discovery.enabled", "false");
        properties.put("spring.cloud.service-registry.auto-registration.enabled", "false");
        properties.put("spring.cloud.nacos.discovery.server-addr", "127.0.0.1:1");
        properties.put("spring.data.redis.host", "127.0.0.1");
        properties.put("spring.data.redis.port", "1");
        properties.put("spring.data.redis.password", "");
        properties.put("spring.ai.openai.api-key", "synthetic-unused-key");
        properties.put("spring.ai.openai.base-url", "http://127.0.0.1:1");
        properties.put("management.health.redis.enabled", "false");
        properties.put("management.tracing.sampling.probability", "0");
        properties.put("management.otlp.tracing.endpoint", "http://127.0.0.1:1/v1/traces");
        properties.put("management.zipkin.tracing.endpoint", "http://127.0.0.1:1/api/v2/spans");
        properties.put("milvus.enabled", "false");
        properties.put("milvus.host", "127.0.0.1");
        properties.put("milvus.port", "1");
        properties.put("vector.init-data", "false");
        properties.put("doctor.agent.knowledge-base.base-url", kbUrl);
        properties.put("doctor.agent.knowledge-base.kb-id", kbId);
        properties.put("doctor.agent.knowledge-base.service-token", token);
        properties.put("doctor.agent.knowledge-base.call-timeout-millis", "600");
        properties.put("doctor.agent.knowledge-base.use-rewrite", "false");
        return properties;
    }
}
