package com.health.agent.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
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
public class AgentMetrics {
    private final MeterRegistry meterRegistry;
    private final Counter executionTotal, executionSuccess, executionFailure, executionPendingApproval,
            executionMaxSteps, duplicateToolSuppressed, approvalApproved, approvalRejected;
    private final Set<String> boundExecutors = ConcurrentHashMap.newKeySet();

    public AgentMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        executionTotal = counter("agent.execution.total", "Agent 总执行次数");
        executionSuccess = counter("agent.execution.success", "Agent 执行成功次数");
        executionFailure = counter("agent.execution.failure", "Agent 执行失败次数");
        executionPendingApproval = counter("agent.execution.pending_approval", "Agent 等待审批次数");
        executionMaxSteps = counter("agent.execution.max_steps", "Agent 达到最大步数次数");
        duplicateToolSuppressed = counter("agent.execution.duplicate_tool_suppressed", "Agent 抑制重复工具调用次数");
        approvalApproved = counter("agent.approval.approved", "Agent 任务审批通过次数");
        approvalRejected = counter("agent.approval.rejected", "Agent 任务审批驳回次数");
    }

    private Counter counter(String name, String desc, String... tags) {
        var b = Counter.builder(name).tags(tags);
        if (desc != null) b.description(desc);
        return b.register(meterRegistry);
    }

    private static String safe(String v) { return (v == null || v.isBlank()) ? "unknown" : v; }

    public void recordExecutionStart() { executionTotal.increment(); }

    public void recordExecutionSuccess(int steps, long durationMs) {
        executionSuccess.increment();
        recordSample("success", steps, durationMs);
        log.debug("Agent 执行成功: steps={}, duration={}ms", steps, durationMs);
    }

    public void recordExecutionFailure(String errorType) { recordExecutionFailure(errorType, 0, 0L); }

    public void recordExecutionFailure(String errorType, int steps, long durationMs) {
        executionFailure.increment();
        recordSample("failure", steps, durationMs);
        counter("agent.execution.failure.by_type", null, "error_type", errorType).increment();
        log.debug("Agent 执行失败: errorType={}", errorType);
    }

    public void recordPendingApproval(String toolName) {
        executionPendingApproval.increment();
        counter("agent.pending_approval.by_tool", null, "tool", toolName).increment();
        log.debug("Agent 等待审批: tool={}", toolName);
    }

    public void recordApprovalDecision(String decision, String taskType) {
        String d = decision == null ? "unknown" : decision, t = taskType == null ? "unknown" : taskType;
        if ("approved".equalsIgnoreCase(d)) approvalApproved.increment();
        else if ("rejected".equalsIgnoreCase(d)) approvalRejected.increment();
        counter("agent.approval.by_decision", "Agent 审批结果分布", "decision", d, "task_type", t).increment();
    }

    public void recordMaxStepsReached(int maxSteps) { recordMaxStepsReached(maxSteps, 0L); }

    public void recordMaxStepsReached(int maxSteps, long durationMs) {
        executionMaxSteps.increment();
        recordSample("max_steps", maxSteps, durationMs);
        log.warn("Agent 达到最大步数: maxSteps={}", maxSteps);
    }

    public void recordDuplicateToolSuppression(String toolName) {
        duplicateToolSuppressed.increment();
        counter("agent.execution.duplicate_tool_suppressed.by_tool", "按工具统计的重复调用抑制次数",
                "tool", toolName == null ? "unknown" : toolName).increment();
    }

    public void recordTokenUsage(int prompt, int completion, int total) {
        meterRegistry.counter("agent.tokens.prompt").increment(prompt);
        meterRegistry.counter("agent.tokens.completion").increment(completion);
        meterRegistry.counter("agent.tokens.total").increment(total);
        log.debug("Token 使用: prompt={}, completion={}, total={}", prompt, completion, total);
    }

    public void recordSessionStatus(String status) { counter("agent.sessions.by_status", "按状态统计的会话数", "status", status).increment(); }

    public void recordKnowledgeRetrieval(String source, String outcome, long durationMs, int resultCount) {
        String s = safe(source), o = safe(outcome);
        counter("agent.kb.retrieval.total", "Knowledge retrieval attempts by source and outcome", "source", s, "outcome", o).increment();
        if (durationMs >= 0) {
            Timer.builder("agent.kb.retrieval.duration").description("Knowledge retrieval duration")
                    .tag("source", s).tag("outcome", o).register(meterRegistry).record(durationMs, TimeUnit.MILLISECONDS);
        }
        DistributionSummary.builder("agent.kb.retrieval.results").description("Knowledge retrieval result count")
                .baseUnit("items").tag("source", s).tag("outcome", o).register(meterRegistry).record(Math.max(resultCount, 0));
    }

    public void recordEvidenceUsage(String stage, String taskType, int evidenceCount, boolean blocked) {
        String st = safe(stage), tt = safe(taskType), blk = Boolean.toString(blocked);
        counter("agent.evidence.usage.total", "Evidence usage distribution by stage", "stage", st, "task_type", tt,
                "evidence_state", evidenceCount > 0 ? "present" : "missing", "blocked", blk).increment();
        DistributionSummary.builder("agent.evidence.count").description("Evidence item count by stage").baseUnit("items")
                .tag("stage", st).tag("task_type", tt).tag("blocked", blk).register(meterRegistry).record(Math.max(evidenceCount, 0));
    }

    public void bindExecutor(String name, ThreadPoolExecutor exec) {
        if (name == null || name.isBlank() || exec == null || !boundExecutors.add(name)) return;
        Gauge.builder("agent.executor.active", exec, ThreadPoolExecutor::getActiveCount).description("Agent executor active thread count").tag("executor", name).register(meterRegistry);
        Gauge.builder("agent.executor.pool.size", exec, ThreadPoolExecutor::getPoolSize).description("Agent executor current pool size").tag("executor", name).register(meterRegistry);
        Gauge.builder("agent.executor.max.pool.size", exec, ThreadPoolExecutor::getMaximumPoolSize).description("Agent executor max pool size").tag("executor", name).register(meterRegistry);
        Gauge.builder("agent.executor.queue.size", exec, e -> e.getQueue().size()).description("Agent executor queue size").tag("executor", name).register(meterRegistry);
        Gauge.builder("agent.executor.queue.remaining", exec, e -> e.getQueue().remainingCapacity()).description("Agent executor remaining queue capacity").tag("executor", name).register(meterRegistry);
    }

    public void recordExecutorRejected(String name) {
        counter("agent.executor.rejected", "Agent executor rejected submissions", "executor", safe(name)).increment();
    }

    public void recordEntryRejected(String entry, String reason, String disposition) {
        counter("agent.entry.rejected", "Agent entry rejected requests",
                "entry", safe(entry), "reason", safe(reason), "disposition", safe(disposition)).increment();
    }

    private void recordSample(String outcome, int steps, long durationMs) {
        if (durationMs >= 0) {
            Timer.builder("agent.execution.duration").tag("outcome", outcome).description("Agent 执行耗时")
                    .register(meterRegistry).record(durationMs, TimeUnit.MILLISECONDS);
        }
        if (steps > 0) meterRegistry.summary("agent.execution.steps").record(steps);
    }
}
