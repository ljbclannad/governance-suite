package com.lx.governance.aichat.metrics;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.ToDoubleFunction;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

@Component
public class AiAsyncExecutorMetrics {

    private final MeterRegistry meterRegistry;
    private final Set<String> boundExecutors = ConcurrentHashMap.newKeySet();

    public AiAsyncExecutorMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void bind(String executorName, ThreadPoolTaskExecutor executor) {
        if (executorName == null || executorName.isBlank() || executor == null || !boundExecutors.add(executorName)) {
            return;
        }
        ThreadPoolExecutor delegate = executor.getThreadPoolExecutor();
        if (delegate == null) {
            return;
        }
        gauge("ai.executor.active", "Active thread count by executor", executorName, delegate, ThreadPoolExecutor::getActiveCount);
        gauge("ai.executor.pool.size", "Current pool size by executor", executorName, delegate, ThreadPoolExecutor::getPoolSize);
        gauge("ai.executor.max.pool.size", "Maximum pool size by executor", executorName, delegate, ThreadPoolExecutor::getMaximumPoolSize);
        gauge("ai.executor.queue.size", "Queue size by executor", executorName, delegate, e -> e.getQueue().size());
        gauge("ai.executor.queue.remaining", "Remaining queue capacity by executor", executorName, delegate, e -> e.getQueue().remainingCapacity());
    }

    private void gauge(String name, String desc, String executorName, ThreadPoolExecutor delegate,
                       ToDoubleFunction<ThreadPoolExecutor> fn) {
        Gauge.builder(name, delegate, fn).description(desc).tag("executor", executorName).register(meterRegistry);
    }

    public void recordRejected(String executorName) {
        String safe = executorName == null || executorName.isBlank() ? "unknown" : executorName;
        Counter.builder("ai.executor.rejected")
                .description("Rejected executor submissions by executor")
                .tag("executor", safe)
                .register(meterRegistry)
                .increment();
    }
}
