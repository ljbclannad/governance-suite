package com.health.agent.metrics;

import com.health.agent.tool.ToolRiskLevel;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class ToolMetrics {
    private final MeterRegistry meterRegistry;
    private final Set<String> boundExecutors = ConcurrentHashMap.newKeySet();

    public ToolMetrics(MeterRegistry meterRegistry) { this.meterRegistry = meterRegistry; }

    public void recordToolCall(String tool, ToolRiskLevel riskLevel) {
        counter("tool.calls.total", "工具调用总次数", "tool", tool, "risk_level", riskLevel.name());
        log.debug("工具调用: tool={}, riskLevel={}", tool, riskLevel);
    }

    public void recordToolSuccess(String tool, long durationMs) {
        counter("tool.calls.success", "工具执行成功次数", "tool", tool);
        recordDuration(tool, "success", durationMs);
        log.debug("工具执行成功: tool={}, duration={}ms", tool, durationMs);
    }

    public void recordToolFailure(String tool, String errorType) { recordToolFailure(tool, errorType, 0L); }

    public void recordToolFailure(String tool, String errorType, long durationMs) {
        counter("tool.calls.failure", "工具执行失败次数", "tool", tool, "error_type", errorType);
        recordDuration(tool, "failure", durationMs);
        log.debug("工具执行失败: tool={}, errorType={}", tool, errorType);
    }

    public void recordToolNeedsApproval(String tool) {
        counter("tool.calls.needs_approval", "工具需要审批次数", "tool", tool);
        log.debug("工具需要审批: tool={}", tool);
    }

    public void recordToolCallByRiskLevel(ToolRiskLevel riskLevel) { counter("tool.calls.by_risk_level", "按风险等级的工具调用次数", "risk_level", riskLevel.name()); }
    public void recordToolPopularity(String tool) { counter("tool.popularity", "工具调用频率统计", "tool", tool); }
    public void recordToolExecutorRejected(String name) { counter("tool.executor.rejected", "工具执行线程池拒绝次数", "executor", name); }

    public void bindToolExecutor(String name, ThreadPoolExecutor exec) {
        if (!boundExecutors.add(name)) return;
        Gauge.builder("tool.executor.active", exec, ThreadPoolExecutor::getActiveCount).tag("executor", name).description("工具执行线程池活跃线程数").register(meterRegistry);
        Gauge.builder("tool.executor.pool.size", exec, ThreadPoolExecutor::getPoolSize).tag("executor", name).description("工具执行线程池当前大小").register(meterRegistry);
        Gauge.builder("tool.executor.queue.size", exec, e -> e.getQueue().size()).tag("executor", name).description("工具执行线程池队列积压数").register(meterRegistry);
        Gauge.builder("tool.executor.queue.remaining", exec, e -> e.getQueue().remainingCapacity()).tag("executor", name).description("工具执行线程池队列剩余容量").register(meterRegistry);
        Gauge.builder("tool.executor.max.pool.size", exec, ThreadPoolExecutor::getMaximumPoolSize).tag("executor", name).description("工具执行线程池最大线程数").register(meterRegistry);
    }

    private void counter(String name, String desc, String... tags) { Counter.builder(name).tags(tags).description(desc).register(meterRegistry).increment(); }

    private void recordDuration(String tool, String outcome, long ms) {
        if (ms >= 0) Timer.builder("tool.execution.duration").tag("tool", tool).tag("outcome", outcome).description("工具执行耗时")
                .register(meterRegistry).record(ms, TimeUnit.MILLISECONDS);
    }
}
