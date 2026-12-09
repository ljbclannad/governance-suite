package com.health.agent.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class VectorMetrics {
    private final MeterRegistry meterRegistry;

    public VectorMetrics(MeterRegistry meterRegistry) { this.meterRegistry = meterRegistry; }

    public void recordSearchRequest(int topK) {
        Counter.builder("vector.search.requests").description("向量检索请求总数").register(meterRegistry).increment();
        meterRegistry.summary("vector.search.topk").record(topK);
    }

    public void recordSearchSuccess(int resultCount, long durationMs) {
        Counter.builder("vector.search.success").description("向量检索成功次数").register(meterRegistry).increment();
        recordSearchDuration("success", durationMs);
        meterRegistry.summary("vector.search.results").record(resultCount);
        log.debug("向量检索成功: results={}, duration={}ms", resultCount, durationMs);
    }

    public void recordSearchFailure(String errorType) { recordSearchFailure(errorType, 0L); }

    public void recordSearchFailure(String errorType, long durationMs) {
        Counter.builder("vector.search.failure").tag("error_type", errorType).description("向量检索失败次数").register(meterRegistry).increment();
        recordSearchDuration("failure", durationMs);
        log.debug("向量检索失败: errorType={}", errorType);
    }

    public void recordInsert(int count, long durationMs) {
        Counter.builder("vector.insert.total").description("向量插入总数").register(meterRegistry).increment(count);
        Timer.builder("vector.insert.duration").description("向量插入耗时").register(meterRegistry).record(durationMs, TimeUnit.MILLISECONDS);
        log.debug("向量插入: count={}, duration={}ms", count, durationMs);
    }

    public void recordEmbeddingGeneration(long durationMs, boolean isMock) {
        String mode = isMock ? "mock" : "real";
        Counter.builder("vector.embedding.generated").tag("mode", mode).description("Embedding 生成次数").register(meterRegistry).increment();
        Timer.builder("vector.embedding.duration").tag("mode", mode).description("Embedding 生成耗时").register(meterRegistry).record(durationMs, TimeUnit.MILLISECONDS);
    }

    public void recordCacheHit() { Counter.builder("vector.cache.hits").description("向量检索缓存命中次数").register(meterRegistry).increment(); }
    public void recordCacheMiss() { Counter.builder("vector.cache.misses").description("向量检索缓存未命中次数").register(meterRegistry).increment(); }

    private void recordSearchDuration(String outcome, long ms) {
        if (ms >= 0) Timer.builder("vector.search.duration").tag("outcome", outcome).description("向量检索耗时")
                .register(meterRegistry).record(ms, TimeUnit.MILLISECONDS);
    }
}
