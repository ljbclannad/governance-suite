package com.health.agent.engine;

import com.alibaba.fastjson2.JSON;
import com.health.agent.exception.AgentException;
import com.health.agent.metrics.ToolMetrics;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.ActionResult;
import com.health.agent.model.PendingTask;
import com.health.agent.model.TaskStatus;
import com.health.agent.service.agent.AgentAuditService;
import com.health.agent.service.agent.PendingTaskService;
import com.health.agent.tool.*;
import com.lx.governance.agentplatform.model.*;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.*;

@Slf4j
@Service
public class ActionExecutor {
    private static final String TOOL_EXECUTOR_NAME = "agent-tool-executor";

    @Autowired private ToolRegistry toolRegistry;
    @Autowired private PendingTaskService pendingTaskService;
    @Autowired private AgentAuditService agentAuditService;
    @Autowired private ToolMetrics toolMetrics;
    @Autowired private ToolInputValidator toolInputValidator;
    @Autowired private PlatformToolOutputAdapter platformToolOutputAdapter;

    @Value("${agent.tool-timeout-millis:3000}") private long toolTimeoutMillis;
    @Value("${agent.tool-executor.core-pool-size:8}") private int toolExecutorCorePoolSize;
    @Value("${agent.tool-executor.max-pool-size:16}") private int toolExecutorMaxPoolSize;
    @Value("${agent.tool-executor.queue-capacity:64}") private int toolExecutorQueueCapacity;
    @Value("${agent.tool-executor.keep-alive-millis:60000}") private long toolExecutorKeepAliveMillis;

    private volatile ThreadPoolExecutor toolExecutor;
    private final ConcurrentMap<String, RateLimitWindow> rateLimitWindows = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, CircuitBreakerState> circuitBreakerStates = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, PlatformToolOutput> idempotentOutputs = new ConcurrentHashMap<>();

    public ActionResult execute(ActionDecision action, String customerId, String doctorId, String sessionId) {
        return execute(action, customerId, doctorId, sessionId, null);
    }

    public ActionResult execute(
            ActionDecision action, String customerId, String doctorId, String sessionId, AgentAccessContext accessContext) {
        Tool tool = toolRegistry.getTool(action.getToolName());
        if (tool == null) return ActionResult.error("UNKNOWN_TOOL", "未知工具: " + action.getToolName());
        ToolDefinition def = toolRegistry.getDefinition(action.getToolName());
        ToolRiskLevel risk = resolveRiskLevel(tool, def);
        if (!ToolAccessPolicy.allows(def, accessContext)) {
            toolMetrics.recordToolFailure(tool.getName(), "TOOL_ACCESS_DENIED");
            auditTool(def, sessionId, customerId, doctorId, null, tool.getName(), action.getInput(), null, risk, "TOOL_ACCESS_DENIED");
            return ActionResult.error("TOOL_ACCESS_DENIED", "工具无权限: " + tool.getName());
        }
        log.info("执行工具: {}, 风险等级: {}", tool.getName(), risk);
        toolMetrics.recordToolCall(tool.getName(), risk);
        toolMetrics.recordToolCallByRiskLevel(risk);
        toolMetrics.recordToolPopularity(tool.getName());

        Map<String, Object> normalizedInput;
        try {
            normalizedInput = toolInputValidator.validateAndNormalize(tool, action.getInput());
        } catch (AgentException e) {
            toolMetrics.recordToolFailure(tool.getName(), "INVALID_TOOL_INPUT");
            auditTool(def, sessionId, customerId, doctorId, null, tool.getName(), action.getInput(), null, risk, "INVALID_TOOL_INPUT");
            return buildErrorResult(e);
        }
        PlatformToolOutput cached = (def != null && def.getIdempotencyPolicy() == ToolIdempotencyPolicy.IDEMPOTENT)
                ? idempotentOutputs.get(tool.getName() + "::" + JSON.toJSONString(normalizedInput)) : null;
        if (cached != null) {
            auditTool(def, sessionId, customerId, doctorId, null, tool.getName(), normalizedInput, cached, risk, "IDEMPOTENT_REPLAY");
            return ActionResult.success(cached);
        }
        return switch (risk) {
            case LOW, MEDIUM -> executeDirectly(tool, def, normalizedInput, sessionId, customerId, doctorId, null, risk);
            case HIGH -> {
                toolMetrics.recordToolNeedsApproval(tool.getName());
                yield createPendingTask(customerId, doctorId, sessionId, tool,
                        ActionDecision.builder().toolName(action.getToolName()).input(normalizedInput).reason(action.getReason()).build());
            }
        };
    }

    public ActionResult executeApprovedAction(ActionDecision action) {
        Tool tool = toolRegistry.getTool(action.getToolName());
        if (tool == null) return ActionResult.error("UNKNOWN_TOOL", "未知工具: " + action.getToolName());
        ToolDefinition def = toolRegistry.getDefinition(action.getToolName());
        return executeDirectly(tool, def, toolInputValidator.validateAndNormalize(tool, action.getInput()),
                null, null, null, null, resolveRiskLevel(tool, def));
    }

    private ActionResult executeDirectly(
            Tool tool, ToolDefinition def, Map<String, Object> input,
            String sessionId, String customerId, String doctorId, String goal, ToolRiskLevel risk) {
        long start = System.currentTimeMillis();
        try {
            Object rawOutput = executeWithPolicy(tool, def, input);
            PlatformToolOutput output = platformToolOutputAdapter.toPlatformOutput(
                    tool.getName(), tool.getDescription(), rawOutput, ToolRegistry.resolveContextSlot(tool.getName()));
            if (def != null && def.getIdempotencyPolicy() == ToolIdempotencyPolicy.IDEMPOTENT) {
                idempotentOutputs.put(tool.getName() + "::" + JSON.toJSONString(input), output);
            }
            CircuitBreakerState cb = circuitBreakerStates.get(tool.getName());
            if (cb != null) cb.reset();
            toolMetrics.recordToolSuccess(tool.getName(), System.currentTimeMillis() - start);
            auditTool(def, sessionId, customerId, doctorId, goal, tool.getName(), input, output, risk, "SUCCESS");
            return ActionResult.success(output);
        } catch (Exception e) {
            log.error("工具执行失败: {}", tool.getName(), e);
            if (def != null && def.getCircuitBreakerFailureThreshold() > 0 && def.getCircuitOpenMillis() > 0) {
                circuitBreakerStates.computeIfAbsent(tool.getName(), ignored -> new CircuitBreakerState())
                        .recordFailure(def.getCircuitBreakerFailureThreshold(), def.getCircuitOpenMillis());
            }
            toolMetrics.recordToolFailure(tool.getName(), e.getClass().getSimpleName(), System.currentTimeMillis() - start);
            auditTool(def, sessionId, customerId, doctorId, goal, tool.getName(), input, null, risk, "ERROR");
            return buildErrorResult(e);
        }
    }

    private Object executeWithPolicy(Tool tool, ToolDefinition def, Map<String, Object> input) throws Exception {
        if (def != null && def.getQpsLimit() > 0
                && !rateLimitWindows.computeIfAbsent(tool.getName(), k -> new RateLimitWindow()).tryAcquire(def.getQpsLimit())) {
            throw new AgentException("TOOL_THROTTLED: 工具 `%s` 已达到限流阈值".formatted(tool.getName()));
        }
        if (def != null && def.getCircuitBreakerFailureThreshold() > 0 && def.getCircuitOpenMillis() > 0
                && circuitBreakerStates.computeIfAbsent(tool.getName(), k -> new CircuitBreakerState()).isOpen()) {
            throw new AgentException("TOOL_CIRCUIT_OPEN: 工具 `%s` 当前已熔断".formatted(tool.getName()));
        }
        ToolRetryPolicy retry = def != null && def.getRetryPolicy() != null ? def.getRetryPolicy() : ToolRetryPolicy.noRetry();
        int maxAttempts = Math.max(1, retry.getMaxAttempts());
        long timeoutMs = def != null && def.getTimeoutMs() > 0 ? def.getTimeoutMs() : toolTimeoutMillis;
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try { return executeWithTimeout(tool, input, timeoutMs); }
            catch (Exception e) {
                last = e;
                if (!shouldRetry(e, retry, attempt, maxAttempts)) throw e;
                if (retry.getBackoffMs() > 0) {
                    try { Thread.sleep(retry.getBackoffMs()); }
                    catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new AgentException("工具重试等待被中断", ie); }
                }
            }
        }
        throw last != null ? last : new AgentException("工具执行失败: " + tool.getName());
    }

    private Object executeWithTimeout(Tool tool, Map<String, Object> input, long timeoutMs) throws Exception {
        Future<Object> future = getToolExecutor().submit(() -> tool.getExecutor().execute(input));
        try { return future.get(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (TimeoutException e) { future.cancel(true); throw new AgentException("TIMEOUT: 工具 `%s` 执行超过 %dms".formatted(tool.getName(), timeoutMs), e); }
        catch (ExecutionException e) { Throwable c = e.getCause(); if (c instanceof Exception ex) throw ex; throw new AgentException("工具执行失败: " + tool.getName(), c); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AgentException("工具执行被中断: " + tool.getName(), e); }
    }

    private void auditTool(ToolDefinition def, String sessionId, String customerId, String doctorId, String goal,
                           String toolName, Object input, Object output, ToolRiskLevel risk, String status) {
        if (def == null || def.isAuditEnabled()) {
            agentAuditService.recordToolExecution(sessionId, customerId, doctorId, goal, toolName,
                    JSON.toJSONString(input), output != null ? JSON.toJSONString(output) : null, risk.name(), status);
        }
    }

    private boolean shouldRetry(Exception e, ToolRetryPolicy retry, int attempt, int maxAttempts) {
        if (attempt >= maxAttempts || !(e instanceof AgentException ae) || ae.getMessage() == null) return false;
        return (ae.getMessage().startsWith("TIMEOUT") && retry.isRetryOnTimeout())
                || (ae.getMessage().startsWith("TOOL_THROTTLED") && retry.isRetryOnThrottled());
    }

    private ActionResult buildErrorResult(Exception e) {
        String msg = e != null && e.getMessage() != null ? e.getMessage() : "unknown";
        int idx = msg.indexOf(':');
        return ActionResult.error(idx > 0 ? msg.substring(0, idx).trim() : "TOOL_EXECUTION_ERROR", msg);
    }

    private ToolRiskLevel resolveRiskLevel(Tool tool, ToolDefinition def) {
        if (def == null || def.getRiskLevel() == null || def.getRiskLevel().isBlank()) return tool.getRiskLevel();
        try { return ToolRiskLevel.valueOf(def.getRiskLevel()); } catch (IllegalArgumentException ignore) { return tool.getRiskLevel(); }
    }

    private ThreadPoolExecutor getToolExecutor() {
        if (toolExecutor == null) {
            synchronized (this) {
                if (toolExecutor == null) {
                    ThreadPoolExecutor ex = new ThreadPoolExecutor(toolExecutorCorePoolSize, toolExecutorMaxPoolSize,
                            toolExecutorKeepAliveMillis, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(toolExecutorQueueCapacity),
                            r -> { Thread t = new Thread(r, TOOL_EXECUTOR_NAME); t.setDaemon(true); return t; },
                            (r, pool) -> { toolMetrics.recordToolExecutorRejected(TOOL_EXECUTOR_NAME); throw new RejectedExecutionException("工具执行线程池已饱和"); });
                    ex.allowCoreThreadTimeOut(true);
                    toolMetrics.bindToolExecutor(TOOL_EXECUTOR_NAME, ex);
                    toolExecutor = ex;
                }
            }
        }
        return toolExecutor;
    }

    private ActionResult createPendingTask(String customerId, String doctorId, String sessionId, Tool tool, ActionDecision action) {
        LocalDateTime now = LocalDateTime.now();
        PendingTask task = PendingTask.builder().agentSessionId(sessionId).customerId(customerId).doctorId(doctorId)
                .toolName(tool.getName()).toolDescription(tool.getDescription()).inputJson(JSON.toJSONString(action.getInput()))
                .reason(action.getReason()).status(TaskStatus.PENDING.name()).createdAt(now).expireAt(now.plusHours(24)).build();
        pendingTaskService.save(task);
        agentAuditService.recordPendingTaskCreated(task, null);
        log.info("创建待确认任务: taskId={}, tool={}, customerId={}", task.getId(), tool.getName(), customerId);
        return ActionResult.pendingApproval(task);
    }

    @PreDestroy
    void shutdownExecutor() { if (toolExecutor != null) toolExecutor.shutdownNow(); }

    private static final class RateLimitWindow {
        private long windowEpochSecond = -1L;
        private int count = 0;

        synchronized boolean tryAcquire(int limit) {
            long sec = System.currentTimeMillis() / 1000L;
            if (windowEpochSecond != sec) { windowEpochSecond = sec; count = 0; }
            if (count >= limit) return false;
            count++;
            return true;
        }
    }

    private static final class CircuitBreakerState {
        private int consecutiveFailures = 0;
        private long openUntilEpochMillis = 0L;

        synchronized boolean isOpen() { return openUntilEpochMillis > System.currentTimeMillis(); }
        synchronized void recordFailure(int threshold, long openMs) {
            if (++consecutiveFailures >= threshold) { openUntilEpochMillis = System.currentTimeMillis() + openMs; consecutiveFailures = 0; }
        }
        synchronized void reset() { consecutiveFailures = 0; openUntilEpochMillis = 0L; }
    }
}
