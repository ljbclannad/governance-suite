package com.lx.governance.vectormemory.acceptance;

import com.lx.governance.vectormemory.VectorMemoryServiceApplication;
import com.lx.governance.vectormemory.mapper.AiGroupMemoryMapper;
import com.lx.governance.vectormemory.application.governance.MemoryLifecycleGovernanceService;
import com.lx.governance.vectormemory.config.MemoryLifecycleProperties;
import com.lx.governance.vectormemory.config.MemoryRetrievalProperties;
import com.lx.governance.vectormemory.config.MilvusVectorStoreConfig;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.vectorstore.VectorStore;
import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.DescribeIndexResponse;
import io.milvus.grpc.IndexDescription;
import io.milvus.param.R;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.support.AopUtils;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.listener.AbstractMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import com.zaxxer.hikari.HikariDataSource;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import static org.awaitility.Awaitility.await;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** 完整主应用启动；仅替换外部连接边界，不替换业务服务和 Mapper。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_MYSQL_ENABLED", matches = "true")
class VectorMemoryApplicationSmokeTest {
    @Test
    void fullApplicationStartsServesHealthAndReleasesPort() throws Exception {
        Set<Thread> previousThreads = Thread.getAllStackTraces().keySet();
        Map<String, Object> properties = properties();
        ConnectionFactory rabbit = mock(ConnectionFactory.class);
        RedisConnectionFactory redis = mock(RedisConnectionFactory.class);
        MilvusServiceClient milvus = mock(MilvusServiceClient.class);
        when(milvus.hasCollection(any())).thenReturn(R.success(true));
        when(milvus.describeIndex(any())).thenReturn(R.success(DescribeIndexResponse.newBuilder()
                .addIndexDescriptions(IndexDescription.getDefaultInstance()).build()));
        when(milvus.loadCollection(any())).thenReturn(R.success(null));
        EmbeddingModel embedding = mock(EmbeddingModel.class);
        ChatModel chat = mock(ChatModel.class);
        ServletWebServerApplicationContext context = null;
        HikariDataSource pool = null;
        int port = -1;
        try {
            context = (ServletWebServerApplicationContext) new SpringApplicationBuilder(VectorMemoryServiceApplication.class)
                    .registerShutdownHook(false)
                    .initializers(application -> {
                        application.getEnvironment().getPropertySources().addFirst(new MapPropertySource("smoke", properties));
                        application.getBeanFactory().registerSingleton("smokeRabbitConnectionFactory", rabbit);
                        application.getBeanFactory().registerSingleton("smokeRedisConnectionFactory", redis);
                        // 配置类定义注册完毕后替换最底层客户端，保留两个真实 VectorStore 工厂的装配。
                        application.addBeanFactoryPostProcessor(factory -> {
                            factory.registerSingleton("milvusServiceClient", milvus);
                            factory.registerSingleton("dashscopeEmbeddingModel", embedding);
                            factory.registerSingleton("openAiChatModel", chat);
                        });
                    }).run("--logging.config=classpath:logback-application-smoke.xml",
                            "--spring.cloud.bootstrap.enabled=false", "--spring.cloud.nacos.discovery.enabled=false",
                            "--spring.cloud.nacos.config.enabled=false");
            port = context.getWebServer().getPort();
            pool = context.getBean(HikariDataSource.class);
            assertThat(port).isPositive();
            assertThat(context.getBean(MilvusVectorStoreConfig.class)).isNotNull();
            assertThat(context.getBean(MilvusServiceClient.class)).isSameAs(milvus);
            assertThat(context.getBean("dashscopeEmbeddingModel")).isSameAs(embedding);
            assertThat(context.getBean("openAiChatModel")).isSameAs(chat);
            assertThat(context.getBean("groupMemoryVectorStore", VectorStore.class)).isNotNull();
            assertThat(context.getBean("userMemoryVectorStore", VectorStore.class)).isNotNull();
            assertThat(context.getBean(MemoryLifecycleProperties.class).getRetention().getSymptomTtlDays()).isEqualTo(17);
            assertThat(context.getBean(MemoryRetrievalProperties.class).getRerank().isEnabled()).isFalse();
            assertThat(context.getBean(AiGroupMemoryMapper.class)).isNotNull();
            assertThat(AopUtils.isAopProxy(context.getBean(MemoryLifecycleGovernanceService.class))).isTrue();
            assertThat(new JdbcTemplate(context.getBean(DataSource.class)).queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
            RabbitListenerEndpointRegistry registry = context.getBean(RabbitListenerEndpointRegistry.class);
            assertThat(registry.getListenerContainers()).isNotEmpty().allSatisfy(container -> {
                assertThat(((AbstractMessageListenerContainer) container).getAcknowledgeMode()).isEqualTo(AcknowledgeMode.AUTO);
                assertThat(container.isAutoStartup()).isFalse();
                assertThat(container.isRunning()).isFalse();
            });
            HttpResponse<String> response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
                    .send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/health"))
                            .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            JsonNode health = new ObjectMapper().readTree(response.body());
            assertThat(health.path("status").asText()).isEqualTo("UP");
            assertThat(health.path("components").path("db").path("status").asText()).isEqualTo("UP");
            verify(rabbit, never()).createConnection();
            verify(redis, never()).getConnection();
        } finally {
            if (context != null) {
                context.close();
                assertThat(context.isActive()).isFalse();
                if (pool != null) { assertThat(pool.isClosed()).isTrue(); }
                await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                        assertThat(Thread.getAllStackTraces().keySet().stream()
                                .filter(thread -> !previousThreads.contains(thread))
                                .filter(thread -> thread.getName().startsWith("BatchSpanProcessor_WorkerThread"))
                                .filter(Thread::isAlive)).isEmpty());
                try (ServerSocket released = new ServerSocket()) {
                    released.setReuseAddress(true);
                    released.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port));
                }
            }
        }
    }

    private static Map<String, Object> properties() {
        String url = System.getenv("AI_TEST_MYSQL_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/governance(?:\\?.*)?")) {
            throw new IllegalArgumentException("启动冒烟仅允许本地 127.0.0.1 governance 临时库");
        }
        Map<String, Object> properties = new HashMap<>();
        properties.put("server.port", "0");
        properties.put("management.tracing.enabled", "false");
        properties.put("server.address", "127.0.0.1");
        properties.put("spring.datasource.url", url);
        properties.put("spring.datasource.username", System.getenv("AI_TEST_MYSQL_USERNAME"));
        properties.put("spring.datasource.password", System.getenv("AI_TEST_MYSQL_PASSWORD"));
        properties.put("spring.datasource.hikari.maximum-pool-size", "2");
        properties.put("spring.datasource.hikari.minimum-idle", "0");
        properties.put("spring.cloud.nacos.discovery.server-addr", "127.0.0.1:1");
        properties.put("spring.data.redis.host", "127.0.0.1");
        properties.put("spring.data.redis.port", "1");
        properties.put("spring.rabbitmq.host", "127.0.0.1");
        properties.put("spring.rabbitmq.port", "1");
        properties.put("spring.cloud.nacos.discovery.enabled", "false");
        properties.put("spring.cloud.nacos.config.enabled", "false");
        properties.put("spring.cloud.discovery.enabled", "false");
        properties.put("spring.rabbitmq.listener.simple.auto-startup", "false");
        properties.put("spring.rabbitmq.dynamic", "false");
        properties.put("management.health.redis.enabled", "false");
        properties.put("management.health.rabbit.enabled", "false");
        properties.put("ai-context.service-token", "synthetic-smoke-token");
        properties.put("ai-context.legacy-mq-rpc-enabled", "false");
        properties.put("spring.ai.openai.api-key", "synthetic-smoke-key");
        properties.put("spring.ai.openai.base-url", "http://127.0.0.1:1");
        properties.put("spring.ai.dashscope.api-key", "synthetic-smoke-key");
        properties.put("spring.ai.dashscope.base-url", "http://127.0.0.1:1");
        properties.put("spring.ai.vectorstore.milvus.client.host", "127.0.0.1");
        properties.put("spring.ai.vectorstore.milvus.client.port", "1");
        properties.put("memory.lifecycle.retention.symptom-ttl-days", "17");
        properties.put("memory.lifecycle.task.initial-delay-ms", "3600000");
        properties.put("memory.retrieval.rerank.enabled", "false");
        properties.put("milvus.reset-collections-on-startup", "false");
        properties.put("spring.main.lazy-initialization", "false");
        properties.put("spring.main.allow-circular-references", "false");
        return properties;
    }
}
