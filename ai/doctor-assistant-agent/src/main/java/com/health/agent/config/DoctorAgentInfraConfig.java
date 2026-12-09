package com.health.agent.config;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.metrics.ToolMetrics;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.StringRedisSerializer;

@Configuration
@EnableCaching
@EnableConfigurationProperties(KnowledgeBaseSearchProperties.class)
public class DoctorAgentInfraConfig {
    @Bean(name = "agentStreamExecutor", destroyMethod = "shutdownNow")
    public ThreadPoolExecutor agentStreamExecutor(
            @Value("${agent.sse.executor.core-pool-size:4}") int core,
            @Value("${agent.sse.executor.max-pool-size:8}") int max,
            @Value("${agent.sse.executor.queue-capacity:64}") int cap,
            @Value("${agent.sse.executor.keep-alive-millis:60000}") long keepAlive, AgentMetrics metrics) {
        return agentExecutor("agent-stream-executor", core, max, cap, keepAlive, "agent-stream-", "agent-stream-executor 已饱和", metrics);
    }

    @Bean(name = "patientTaskStreamExecutor", destroyMethod = "shutdownNow")
    public ThreadPoolExecutor patientTaskStreamExecutor(
            @Value("${agent.patient-task-stream.executor.core-pool-size:2}") int core,
            @Value("${agent.patient-task-stream.executor.max-pool-size:4}") int max,
            @Value("${agent.patient-task-stream.executor.queue-capacity:32}") int cap,
            @Value("${agent.patient-task-stream.executor.keep-alive-millis:60000}") long keepAlive, AgentMetrics metrics) {
        return agentExecutor("patient-task-stream-executor", core, max, cap, keepAlive, "patient-task-stream-", "patient-task-stream-executor 已饱和", metrics);
    }

    @Bean(name = "deepSeekRequestExecutor", destroyMethod = "shutdownNow")
    public ThreadPoolExecutor deepSeekRequestExecutor(
            @Value("${agent.deepseek.executor.core-pool-size:4}") int core,
            @Value("${agent.deepseek.executor.max-pool-size:8}") int max,
            @Value("${agent.deepseek.executor.queue-capacity:32}") int cap,
            @Value("${agent.deepseek.executor.keep-alive-millis:60000}") long keepAlive, AgentMetrics metrics) {
        return agentExecutor("deepseek-request-executor", core, max, cap, keepAlive, "deepseek-request-", "DeepSeek 请求线程池已饱和", metrics);
    }

    @Bean(name = "agentToolExecutor", destroyMethod = "shutdownNow")
    public ThreadPoolExecutor agentToolExecutor(
            @Value("${agent.tool-executor.core-pool-size:8}") int core,
            @Value("${agent.tool-executor.max-pool-size:16}") int max,
            @Value("${agent.tool-executor.queue-capacity:64}") int cap,
            @Value("${agent.tool-executor.keep-alive-millis:60000}") long keepAlive, ToolMetrics toolMetrics) {
        ThreadPoolExecutor exec = executor(core, max, cap, keepAlive, "agent-tool-executor-",
                () -> toolMetrics.recordToolExecutorRejected("agent-tool-executor"), "工具执行线程池已饱和");
        toolMetrics.bindToolExecutor("agent-tool-executor", exec);
        return exec;
    }

    private static ThreadPoolExecutor agentExecutor(String name, int core, int max, int cap, long keepAlive,
            String prefix, String msg, AgentMetrics metrics) {
        ThreadPoolExecutor exec = executor(core, max, cap, keepAlive, prefix, () -> metrics.recordExecutorRejected(name), msg);
        metrics.bindExecutor(name, exec);
        return exec;
    }

    private static ThreadPoolExecutor executor(int core, int max, int cap, long keepAlive, String prefix,
            Runnable onReject, String rejectMsg) {
        AtomicInteger idx = new AtomicInteger();
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, prefix + idx.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor exec = new ThreadPoolExecutor(core, max, keepAlive, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(cap), factory, (r, t) -> { onReject.run(); throw new RejectedExecutionException(rejectMsg); });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    @Bean @Primary
    public ObjectMapper objectMapper() {
        return new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
                .registerModule(new JavaTimeModule()).disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Bean
    public CacheManager cacheManager(RedisConnectionFactory connectionFactory) {
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule())
                .activateDefaultTyping(LaissezFaireSubTypeValidator.instance, ObjectMapper.DefaultTyping.NON_FINAL, JsonTypeInfo.As.PROPERTY);
        RedisCacheConfiguration def = RedisCacheConfiguration.defaultCacheConfig().entryTtl(Duration.ofMinutes(30))
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(new GenericJackson2JsonRedisSerializer(om)))
                .disableCachingNullValues();
        Map<String, RedisCacheConfiguration> perCache = Map.of(
                "patientProfile", def.entryTtl(Duration.ofHours(1)),
                "weightRecords", def.entryTtl(Duration.ofMinutes(30)),
                "chatHistory", def.entryTtl(Duration.ofMinutes(15)),
                "prescriptionHistory", def.entryTtl(Duration.ofHours(1)),
                "vectorSearch", def.entryTtl(Duration.ofMinutes(10)),
                "healthKnowledge", def.entryTtl(Duration.ofHours(2)),
                "agentSession", def.entryTtl(Duration.ofMinutes(5)));
        return RedisCacheManager.builder(connectionFactory).cacheDefaults(def).withInitialCacheConfigurations(perCache).transactionAware().build();
    }

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI().info(new Info().title("医生助手 ReAct Agent API").version("1.0.0")
                        .description("基于 ReAct (Reasoning + Acting) 架构的智能医生助手系统，支持自主推理、多步决策、三级风险分级与人工审批恢复。")
                        .contact(new Contact().name("Health AI Team").email("support@health-ai.com"))
                        .license(new License().name("Apache 2.0").url("https://www.apache.org/licenses/LICENSE-2.0.html")))
                .servers(List.of(
                        new Server().url("http://localhost:8088").description("本地开发环境"),
                        new Server().url("http://localhost:8088").description("Docker 环境")));
    }

    @Bean
    InitializingBean embeddingRuntimeGuard(Environment env, @Value("${embedding.use-mock:true}") boolean useMock) {
        return () -> {
            if (useMock && Arrays.stream(env.getActiveProfiles()).anyMatch(p -> "prod".equalsIgnoreCase(p) || "production".equalsIgnoreCase(p))) {
                throw new IllegalStateException("生产环境禁止使用 Mock Embedding，请关闭 embedding.use-mock");
            }
        };
    }
}
