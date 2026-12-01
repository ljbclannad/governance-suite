package com.lx.governance.aichat.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.AiChatServiceApplication;
import com.lx.governance.aichat.config.RestClientConfig;
import com.lx.governance.aichat.client.KnowledgeAnswerGenerator;
import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import com.lx.governance.aichat.context.ConversationHistoryManager;
import com.lx.governance.aichat.service.KnowledgeBaseQaClient;
import com.lx.governance.aichat.service.MedicalKnowledgeQaService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStringCommands.SetOption;
import org.springframework.data.redis.core.types.Expiration;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 患者 HTTP → 真实聊天应用 → 真实知识库应用；仅替代模型、Redis、ES 外部边界。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChatKnowledgeHttpAcceptanceTest {
    private static final String QUERY = "高血压是什么？";
    private static final String EVIDENCE = "SYNTHETIC_KB_PATIENT_EVIDENCE";
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    private JsonNode fixture;
    private ServletWebServerApplicationContext application;
    private HttpServer elasticsearch;
    private String chatUrl;
    private String conversationId;

    static class KnowledgeModelState {
        final AtomicReference<String> mode = new AtomicReference<>("normal");
        final AtomicInteger calls = new AtomicInteger();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExternalBoundaries {
        @Bean AtomicInteger unexpectedModelCalls() { return new AtomicInteger(); }
        @Bean KnowledgeModelState knowledgeModelState() { return new KnowledgeModelState(); }

        @Bean @Primary ChatModel acceptanceChatModel(AtomicInteger unexpectedModelCalls, KnowledgeModelState state) {
            ChatModel model = mock(ChatModel.class);
            when(model.stream(any(Prompt.class))).thenAnswer(invocation -> {
                Prompt prompt = invocation.getArgument(0);
                boolean intentOnly = prompt.getInstructions().stream()
                        .anyMatch(message -> message.getContent().contains("你是一个专业的医疗健康对话意图分析助手"));
                boolean knowledgeAnswer = prompt.getInstructions().stream().anyMatch(message -> message.getContent().contains("你是患者健康教育知识问答助手"));
                if (knowledgeAnswer) {
                    state.calls.incrementAndGet();
                    assertTrue(prompt.getInstructions().stream().anyMatch(message -> message.getContent().contains(EVIDENCE)),
                            "生成输入必须包含本轮真实检索返回的合成证据");
                    if ("failure".equals(state.mode.get())) return Flux.error(new IllegalStateException("合成模型故障"));
                    if ("timeout".equals(state.mode.get())) return Flux.never();
                    String citation = "invalid".equals(state.mode.get()) ? "E8" : "E1";
                    return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(
                            "{\"answerable\":true,\"statements\":[{\"text\":\"SYNTHETIC_KB_PATIENT_EVIDENCE\",\"citations\":[\"" + citation + "\"]}]}")))));
                }
                if (!intentOnly) {
                    unexpectedModelCalls.incrementAndGet();
                    return Flux.error(new AssertionError("知识答复不能回退到无依据的模型生成"));
                }
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(
                        "{\"currentTopic\":\"合成健康知识\",\"conversationPhase\":\"consulting\",\"userIntent\":\"fact_query\",\"complexity\":\"simple\"}")))));
            });
            when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
                unexpectedModelCalls.incrementAndGet();
                throw new AssertionError("知识答复不能调用普通对话模型");
            });
            return model;
        }

        @Bean RedisConnectionFactory redisConnectionFactory() {
            Map<String, byte[]> values = new ConcurrentHashMap<>();
            RedisConnection connection = mock(RedisConnection.class);
            when(connection.stringCommands()).thenReturn(connection);
            when(connection.get(any(byte[].class))).thenAnswer(invocation ->
                    values.get(Base64.getEncoder().encodeToString(invocation.getArgument(0))));
            when(connection.set(any(byte[].class), any(byte[].class), any(Expiration.class), any(SetOption.class)))
                    .thenAnswer(invocation -> {
                        values.put(Base64.getEncoder().encodeToString(invocation.getArgument(0)), invocation.getArgument(1));
                        return true;
                    });
            RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
            when(factory.getConnection()).thenReturn(connection);
            return factory;
        }
    }

    @BeforeAll void startApplication() throws Exception {
        String fixturePath = System.getenv("AI_TEST_KB_FIXTURE_FILE");
        assertNotNull(fixturePath, "需由统一验收入口提供真实知识库 fixture");
        fixture = json.readTree(Files.readString(Path.of(fixturePath)));
        assertEquals(1, fixture.path("schemaVersion").asInt());
        requireLoopback(fixture.path("baseUrl").asText());
        requireLoopback(fixture.path("controlUrl").asText());
        String database = System.getenv("AI_TEST_MYSQL_URL");
        assertNotNull(database);
        assertTrue(database.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?"));
        elasticsearch = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        elasticsearch.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("X-Elastic-Product", "Elasticsearch");
            exchange.sendResponseHeaders("HEAD".equals(exchange.getRequestMethod()) ? 200 : 503, -1);
            exchange.close();
        });
        elasticsearch.start();
        application = (ServletWebServerApplicationContext) new SpringApplicationBuilder(AiChatServiceApplication.class, ExternalBoundaries.class)
                .run("--server.port=0", "--server.address=127.0.0.1",
                        "--logging.config=classpath:logback-application-smoke.xml",
                        "--spring.main.lazy-initialization=false", "--spring.main.allow-circular-references=false",
                        "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.config.enabled=false",
                        "--spring.cloud.nacos.config.import-check.enabled=false", "--spring.cloud.nacos.discovery.enabled=false",
                        "--spring.cloud.discovery.enabled=false", "--spring.cloud.service-registry.auto-registration.enabled=false",
                        "--spring.cloud.nacos.discovery.server-addr=127.0.0.1:1",
                        "--spring.datasource.url=" + database,
                        "--spring.datasource.username=" + System.getenv("AI_TEST_MYSQL_USERNAME"),
                        "--spring.datasource.password=" + System.getenv("AI_TEST_MYSQL_PASSWORD"),
                        "--spring.datasource.hikari.maximum-pool-size=2", "--spring.datasource.hikari.minimum-idle=0",
                        "--spring.data.redis.host=127.0.0.1", "--spring.data.redis.port=1", "--spring.data.redis.password=",
                        "--spring.rabbitmq.host=127.0.0.1", "--spring.rabbitmq.port=1",
                        "--spring.rabbitmq.username=acceptance", "--spring.rabbitmq.password=acceptance",
                        "--spring.rabbitmq.listener.simple.auto-startup=false", "--spring.rabbitmq.listener.direct.auto-startup=false",
                        "--spring.elasticsearch.uris=http://127.0.0.1:" + elasticsearch.getAddress().getPort(),
                        "--spring.ai.openai.api-key=acceptance-unused-key", "--spring.ai.openai.base-url=http://127.0.0.1:1",
                        "--management.health.redis.enabled=false", "--management.health.rabbit.enabled=false",
                        "--management.health.elasticsearch.enabled=false", "--management.tracing.sampling.probability=0",
                        "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                        "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                        "--ai-chat.async-backlog-alert.enabled=false", "--ai-chat.degradation.enabled=false",
                        "--ai-chat.chat-history.sync-enabled=false", "--ai-chat.chat-history.auto-recommend-enabled=false",
                        "--ai-chat.profile.base-url=http://127.0.0.1:1", "--ai-chat.memory.base-url=http://127.0.0.1:1",
                        "--ai-chat.kb.base-url=" + fixture.path("baseUrl").asText(),
                        "--ai-chat.kb.service-token=" + fixture.path("serviceToken").asText(),
                        "--ai-chat.kb.kb-id=" + dataset().path("kbId").asText(), "--ai-chat.kb.timeout-ms=600",
                        "--ai-chat.kb.generation.timeout-ms=500");
        chatUrl = "http://127.0.0.1:" + application.getWebServer().getPort() + "/api/chat";
    }

    @AfterAll void closeApplication() {
        if (application != null) application.close();
        if (elasticsearch != null) elasticsearch.stop(0);
    }

    @Test void patientSeesOnlyApprovedEvidenceAndGetsSafeRepliesOnFailureAndRevocation() throws Exception {
        control("normal");
        KnowledgeModelState state = application.getBean(KnowledgeModelState.class);
        assertNoEvidence(ask(), "没有检索到足够可靠");
        assertEquals(0, state.calls.get(), "无证据不调用生成模型");
        governance("review", Map.of("expectedRevision", dataset().path("revision").asInt(),
                "reviewStatus", "approved", "reviewer", "合成患者验收审核员"));
        assertEvidence(ask());
        assertEquals(1, state.calls.get());
        try {
            for (String mode : List.of("invalid", "failure", "timeout")) {
                state.mode.set(mode);
                assertNoEvidence(ask(), "未能生成可核对来源");
            }
        } finally {
            state.mode.set("normal");
        }
        assertEquals(4, state.calls.get(), "模型故障不叠加业务重试");
        try {
            control("unauthorized");
            assertNoEvidence(ask(), "医学知识检索服务暂时不可用");
            control("timeout");
            long started = System.nanoTime();
            assertNoEvidence(ask(), "医学知识检索服务暂时不可用");
            assertTrue(Duration.ofNanos(System.nanoTime() - started).toMillis() < 3000,
                    "知识库超时应在客户端时限附近降级，不等待远端慢请求完成");
        } finally {
            control("normal");
        }
        assertEquals(4, state.calls.get(), "检索故障不调用生成模型");
        assertEvidence(ask());
        governance("invalidate", Map.of("expectedRevision", dataset().path("revision").asInt(), "invalidReason", "合成材料撤销"));
        assertNoEvidence(ask(), "没有检索到足够可靠");
        assertEquals(5, state.calls.get(), "撤销后不能引用旧证据或继续生成");
        assertEquals(0, application.getBean(AtomicInteger.class).get(), "各知识路径只能使用检索证据或固定安全回复");
    }

    @Test void invalidServiceIdentitySafelyDegradesThroughRealConfiguredClient() throws Exception {
        // 错误身份单独使用真实配置与公开服务，避免改变正在运行的应用环境或替换内部 Bean。
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                    "ai-chat.kb.base-url=" + fixture.path("baseUrl").asText(),
                    "ai-chat.kb.service-token=wrong-synthetic-service-token", "ai-chat.kb.timeout-ms=600");
            context.register(RestClientConfig.class);
            context.refresh();
            var client = new KnowledgeBaseQaClient(context.getBean("knowledgeBaseRestClient", RestClient.class),
                    true, dataset().path("kbId").asText());
            var reply = new MedicalKnowledgeQaService(client, application.getBean(KnowledgeAnswerGenerator.class), application.getBean(KnowledgeAnswerProperties.class), json, application.getBean(ConversationHistoryManager.class)).answer(QUERY, null);
            assertTrue(reply.answer().contains("医学知识检索服务暂时不可用"));
            assertTrue(reply.patientVisibleEvidence().isEmpty());
            assertFalse(reply.answer().contains("wrong-synthetic-service-token"));
        }
    }

    private JsonNode ask() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("groupId", "synthetic-knowledge-http");
        body.put("requestId", UUID.randomUUID().toString());
        body.put("message", QUERY);
        if (conversationId != null) body.put("conversationId", conversationId);
        JsonNode answer = post(chatUrl, "", "", body);
        assertTrue(answer.path("success").asBoolean());
        assertFalse(answer.path("conversationId").asText().isBlank());
        if (conversationId != null) assertEquals(conversationId, answer.path("conversationId").asText());
        conversationId = answer.path("conversationId").asText();
        assertFalse(answer.hasNonNull("structuredResult"));
        assertFalse(answer.hasNonNull("doctorWorkbenchPayload"));
        assertTrue(answer.path("message").asText().contains("不能替代医生面诊"));
        return answer;
    }

    private void assertEvidence(JsonNode answer) {
        assertTrue(answer.path("message").asText().contains(EVIDENCE), answer.path("message").asText());
        JsonNode evidence = answer.path("patientVisibleEvidence");
        assertEquals(1, evidence.size());
        assertTrue(evidence.get(0).path("summary").asText().contains(EVIDENCE));
        assertEquals("HIGH", evidence.get(0).path("trustLevel").asText());
        assertEquals("E1", evidence.get(0).path("citationId").asText());
        assertFalse(evidence.get(0).path("docId").asText().isBlank());
        assertFalse(evidence.get(0).path("chunkId").asText().isBlank());
        assertEquals(1, evidence.get(0).path("indexRevision").asInt());
        assertFalse(evidence.get(0).path("title").asText().isBlank());
        assertFalse(evidence.get(0).path("source").asText().isBlank());
    }

    private void assertNoEvidence(JsonNode answer, String message) {
        assertTrue(answer.path("message").asText().contains(message), answer.path("message").asText());
        assertTrue(answer.path("patientVisibleEvidence").isArray());
        assertEquals(0, answer.path("patientVisibleEvidence").size());
        assertFalse(answer.toString().contains(EVIDENCE));
    }

    private JsonNode dataset() { return fixture.path("datasets").path("patient"); }

    private void governance(String action, Map<String, Object> body) throws Exception {
        String url = fixture.path("baseUrl").asText() + "/api/kb/" + dataset().path("kbId").asText()
                + "/documents/" + dataset().path("docId").asText() + "/governance/" + action;
        assertTrue(post(url, "X-KB-Service-Token", fixture.path("serviceToken").asText(), body).path("success").asBoolean());
    }

    private void control(String mode) throws Exception {
        post(fixture.path("controlUrl").asText(), "X-Fixture-Control-Token", fixture.path("controlToken").asText(),
                Map.of("retrievalMode", mode));
    }

    private JsonNode post(String url, String header, String token, Map<String, ?> body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json");
        if (!header.isBlank()) builder.header(header, token);
        var response = http.send(builder.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), "真实 HTTP 调用应返回成功状态");
        return json.readTree(response.body());
    }

    private static void requireLoopback(String url) {
        URI uri = URI.create(url);
        assertEquals("http", uri.getScheme());
        assertEquals("127.0.0.1", uri.getHost(), "fixture 只能连接本机隔离服务");
        assertTrue(uri.getPort() > 0);
    }
}
