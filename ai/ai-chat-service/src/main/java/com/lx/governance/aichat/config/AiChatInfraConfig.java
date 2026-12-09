package com.lx.governance.aichat.config;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.lx.governance.agentplatform.runtime.DefaultPlatformContextProjector;
import com.lx.governance.agentplatform.runtime.PlatformContextProjector;
import com.lx.governance.agentplatform.runtime.PlatformMetricsService;
import com.lx.governance.aichat.metrics.AiAsyncExecutorMetrics;

import io.micrometer.core.instrument.MeterRegistry;

@Configuration
@EnableAsync
public class AiChatInfraConfig {

    @Bean
    public PlatformContextProjector platformContextProjector() {
        return new DefaultPlatformContextProjector();
    }

    @Bean
    public PlatformMetricsService platformMetricsService(MeterRegistry meterRegistry) {
        return new PlatformMetricsService(meterRegistry);
    }

    @Bean
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);
        StringRedisSerializer keySerializer = new StringRedisSerializer();
        ObjectMapper om = new ObjectMapper().registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .activateDefaultTyping(LaissezFaireSubTypeValidator.instance,
                        ObjectMapper.DefaultTyping.NON_FINAL, JsonTypeInfo.As.PROPERTY);
        GenericJackson2JsonRedisSerializer.registerNullValueSerializer(om, "@class");
        GenericJackson2JsonRedisSerializer valSerializer = new GenericJackson2JsonRedisSerializer(om);
        template.setKeySerializer(keySerializer);
        template.setHashKeySerializer(keySerializer);
        template.setValueSerializer(valSerializer);
        template.setHashValueSerializer(valSerializer);
        template.afterPropertiesSet();
        return template;
    }

    @Bean(name = "chatExecutor")
    public Executor chatExecutor(AiAsyncExecutorMetrics metrics) {
        return buildExecutor(metrics, "chatExecutor", 10, 20, 200, "chat-");
    }

    @Bean(name = "memoryExtractExecutor")
    public Executor memoryExtractExecutor(AiAsyncExecutorMetrics metrics) {
        return buildExecutor(metrics, "memoryExtractExecutor", 4, 8, 200, "memory-extract-");
    }

    private Executor buildExecutor(AiAsyncExecutorMetrics metrics, String name, int core, int max, int cap, String prefix) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(core);
        executor.setMaxPoolSize(max);
        executor.setQueueCapacity(cap);
        executor.setThreadNamePrefix(prefix);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(60);
        executor.setRejectedExecutionHandler((r, t) -> {
            metrics.recordRejected(name);
            throw new RejectedExecutionException(name + " 已饱和");
        });
        executor.initialize();
        metrics.bind(name, executor);
        return executor;
    }
}
