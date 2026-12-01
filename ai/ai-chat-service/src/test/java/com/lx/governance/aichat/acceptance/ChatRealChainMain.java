package com.lx.governance.aichat.acceptance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.AiChatServiceApplication;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisStringCommands.SetOption;
import org.springframework.data.redis.core.types.Expiration;
import static org.mockito.Mockito.*;

import java.nio.file.StandardOpenOption;
import java.io.BufferedReader;
import java.io.InputStreamReader;
/** 真实患者入口启动器：模型、知识库、历史持久化均为真实组件；Redis/ES 仅隔离外部边界。 */
public final class ChatRealChainMain {
    @TestConfiguration(proxyBeanMethods = false)
    static class ExternalBoundaries {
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
            when(connection.pSetEx(any(byte[].class), anyLong(), any(byte[].class)))
                    .thenAnswer(invocation -> {
                        values.put(Base64.getEncoder().encodeToString(invocation.getArgument(0)), invocation.getArgument(2));
                        return true;
                    });
            when(connection.setEx(any(byte[].class), anyLong(), any(byte[].class)))
                    .thenAnswer(invocation -> {
                        values.put(Base64.getEncoder().encodeToString(invocation.getArgument(0)), invocation.getArgument(2));
                        return true;
                    });
            RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
            when(factory.getConnection()).thenReturn(connection);
            return factory;
        }
    }
    static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("缺少配置：" + name);
        return value;
    }
    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("AI_TEST_REAL_CHAIN_ENABLED"))) throw new IllegalStateException("需显式启用真实链路验收");
        String database = required("AI_TEST_MYSQL_URL");
        if (!database.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?")) throw new IllegalStateException("只接受本机隔离库");
        HttpServer elasticsearch = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        elasticsearch.createContext("/", exchange -> {
            exchange.getResponseHeaders().set("X-Elastic-Product", "Elasticsearch");
            exchange.sendResponseHeaders("HEAD".equals(exchange.getRequestMethod()) ? 200 : 503, -1);
            exchange.close();
        });
        elasticsearch.start();
        try (var application = (ServletWebServerApplicationContext) new SpringApplicationBuilder(AiChatServiceApplication.class, ExternalBoundaries.class)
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
                        "--spring.ai.openai.api-key=" + required("DASHSCOPE_API_KEY"), "--spring.ai.openai.base-url=" + required("AI_TEST_MODEL_URL"), "--spring.ai.openai.chat.options.model=qwen-plus",
                        "--management.health.redis.enabled=false", "--management.health.rabbit.enabled=false",
                        "--management.health.elasticsearch.enabled=false", "--management.tracing.sampling.probability=0",
                        "--management.otlp.tracing.endpoint=http://127.0.0.1:1/v1/traces",
                        "--management.zipkin.tracing.endpoint=http://127.0.0.1:1/api/v2/spans",
                        "--ai-chat.async-backlog-alert.enabled=false", "--ai-chat.degradation.enabled=false",
                        "--ai-chat.chat-history.sync-enabled=false", "--ai-chat.chat-history.auto-recommend-enabled=false",
                        "--ai-chat.profile.base-url=http://127.0.0.1:1", "--ai-chat.memory.base-url=http://127.0.0.1:1",
                        "--ai-chat.kb.base-url=" + required("AI_TEST_KB_URL"),
                        "--ai-chat.kb.service-token=" + required("KB_SERVICE_TOKEN"),
                        "--ai-chat.kb.kb-id=" + required("AI_TEST_KB_ID"), "--ai-chat.kb.timeout-ms=10000")) {
            Path ready = Path.of(required("AI_TEST_CHAT_READY_FILE"));
            Files.writeString(ready, new ObjectMapper().writeValueAsString(Map.of("baseUrl", "http://127.0.0.1:" + application.getWebServer().getPort())), StandardOpenOption.CREATE_NEW);
            var input = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = input.readLine()) != null && !"stop".equals(line.trim())) { }
        } finally { elasticsearch.stop(0); }
    }
}
