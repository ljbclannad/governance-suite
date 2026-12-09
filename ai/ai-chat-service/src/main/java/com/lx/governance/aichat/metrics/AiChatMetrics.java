package com.lx.governance.aichat.metrics;

import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.TaskTriggerReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class AiChatMetrics {
    private final MeterRegistry meterRegistry;
    private final Counter chatRequestCounter, chatErrorCounter, contextCacheHitCounter, contextCacheMissCounter,
            profileCacheHitCounter, profileCacheMissCounter, memoryDuplicateCounter, budgetCompressionCounter,
            agentUpgradeTriggeredCounter, degradationTriggerCounter, intentAnalysisFallbackCounter;
    private final Timer chatResponseTimer, contextAnalysisTimer, profileFetchTimer, memoryRetrievalTimer, embeddingTimer;
    private volatile int currentDegradationLevel;

    public AiChatMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        chatRequestCounter = regCounter("ai.chat.requests", "Total chat requests");
        chatErrorCounter = regCounter("ai.chat.errors", "Total chat errors");
        contextCacheHitCounter = regCounter("ai.context.cache.hit", "Context cache hits");
        contextCacheMissCounter = regCounter("ai.context.cache.miss", "Context cache misses");
        profileCacheHitCounter = regCounter("ai.profile.cache.hit", "Profile cache hits");
        profileCacheMissCounter = regCounter("ai.profile.cache.miss", "Profile cache misses");
        memoryDuplicateCounter = regCounter("ai.memory.duplicate", "Duplicate memories filtered");
        budgetCompressionCounter = regCounter("ai.budget.compression", "Budget compression triggered");
        agentUpgradeTriggeredCounter = regCounter("ai.agent.upgrade.triggered", "Agent upgrade triggered count");
        degradationTriggerCounter = regCounter("ai.degradation.triggers", "Degradation trigger count");
        intentAnalysisFallbackCounter = regCounter("ai.intent.analysis.fallbacks", "意图分析失败或无效结果导致的未确定意图次数");
        chatResponseTimer = regTimer("ai.chat.response.time", "Chat response time");
        contextAnalysisTimer = regTimer("ai.context.analysis.time", "Context analysis time");
        profileFetchTimer = regTimer("ai.profile.fetch.time", "Profile fetch time");
        memoryRetrievalTimer = regTimer("ai.memory.retrieval.time", "Memory retrieval time");
        embeddingTimer = regTimer("ai.embedding.time", "Embedding generation time");
        Gauge.builder("ai.degradation.level", this, m -> m.currentDegradationLevel)
                .description("Current degradation level (0=NORMAL, 1=LIGHT, 2=MEDIUM, 3=HEAVY, 4=CRITICAL, 5=CIRCUIT_BREAK)")
                .register(meterRegistry);
    }

    private Counter regCounter(String name, String desc, String... tags) { return Counter.builder(name).description(desc).tags(tags).register(meterRegistry); }
    private Timer regTimer(String name, String desc, String... tags) { return Timer.builder(name).description(desc).tags(tags).register(meterRegistry); }
    private void recordTimer(String name, String desc, long ms, String... tags) { regTimer(name, desc, tags).record(Duration.ofMillis(Math.max(ms, 0L))); }
    private static String safe(String v, String fallback) { return v == null || v.isBlank() ? fallback : v; }

    public void recordChatRequest() { chatRequestCounter.increment(); }
    public void recordChatError() { chatErrorCounter.increment(); }
    public void recordDegradationTrigger() { degradationTriggerCounter.increment(); }
    public void recordIntentAnalysisFallback() { intentAnalysisFallbackCounter.increment(); }
    public void updateDegradationLevel(int level) { this.currentDegradationLevel = level; }
    public void recordContextCacheHit() { contextCacheHitCounter.increment(); }
    public void recordContextCacheMiss() { contextCacheMissCounter.increment(); }
    public void recordProfileCacheHit() { profileCacheHitCounter.increment(); }
    public void recordProfileCacheMiss() { profileCacheMissCounter.increment(); }
    public void recordMemoryDuplicate() { memoryDuplicateCounter.increment(); }
    public void recordBudgetCompression() { budgetCompressionCounter.increment(); }
    public void recordAgentUpgradeTriggered() { agentUpgradeTriggeredCounter.increment(); }
    public <T> T recordChatResponse(Supplier<T> op) { return chatResponseTimer.record(op); }
    public <T> T recordContextAnalysis(Supplier<T> op) { return contextAnalysisTimer.record(op); }
    public <T> T recordProfileFetch(Supplier<T> op) { return profileFetchTimer.record(op); }
    public <T> T recordMemoryRetrieval(Supplier<T> op) { return memoryRetrievalTimer.record(op); }
    public <T> T recordEmbedding(Supplier<T> op) { return embeddingTimer.record(op); }

    public void recordRewrite(String source, String reason, long ms) {
        String s = safe(source, "UNKNOWN");
        regCounter("ai.rewrite.requests", "Retrieval rewrite requests by source and reason", "source", s, "reason", safe(reason, "unknown")).increment();
        recordTimer("ai.rewrite.time", "Retrieval rewrite processing time by source", ms, "source", s);
    }

    public void recordTaskTriggerDecision(TaskTriggerDecision decision) {
        String route = decision != null && decision.getRoute() != null ? decision.getRoute().name() : "UNKNOWN";
        String task = decision != null && decision.getTaskType() != null ? decision.getTaskType().name() : "UNKNOWN";
        regCounter("ai.task.trigger.decisions", "Task trigger decisions by route and task type", "route", route, "task_type", task).increment();
        if (decision == null || decision.getReasons() == null || decision.getReasons().isEmpty()) {
            regCounter("ai.task.trigger.reasons", "Task trigger reason hits by route, task type and reason",
                    "route", route, "task_type", task, "reason", "UNKNOWN").increment();
            return;
        }
        for (TaskTriggerReason r : decision.getReasons()) {
            regCounter("ai.task.trigger.reasons", "Task trigger reason hits by route, task type and reason",
                    "route", route, "task_type", task, "reason", r != null ? r.name() : "UNKNOWN").increment();
        }
    }

    public void recordAgentInvocation(String taskType, String outcome, long ms) {
        String safeOutcome = safe(outcome, "UNKNOWN");
        regCounter("ai.agent.invocations", "Agent invocation outcome count by task type",
                "task_type", safe(taskType, "UNKNOWN"), "outcome", safeOutcome).increment();
        recordTimer("ai.agent.response.time", "Agent invocation time by outcome", ms, "outcome", safeOutcome);
    }

    public void recordConversationPathLatency(String path, long ms) {
        recordTimer("ai.conversation.path.time", "Conversation latency by path", ms, "path", safe(path, "unknown"));
    }
    public void recordStageLatency(String stage, long ms) {
        recordTimer("ai.chat.stage.time", "Main chat pipeline stage latency", ms, "stage", safe(stage, "unknown"));
    }
    public void recordRouteResult(String routeResult, boolean degraded, long ms) {
        String safeRoute = safe(routeResult, "unknown"), deg = Boolean.toString(degraded);
        regCounter("ai.chat.route.results", "Final chat route result count", "route_result", safeRoute, "degraded", deg).increment();
        recordTimer("ai.chat.route.time", "Final chat route latency by route result", ms, "route_result", safeRoute, "degraded", deg);
    }
    public void recordPatientSafetyInterception(String category) {
        regCounter("ai.patient.safety.interceptions", "Patient safety interceptions by category", "category", safe(category, "UNKNOWN")).increment();
    }
    public void recordAgentFallback(String reason) {
        regCounter("ai.agent.fallbacks", "Agent fallback count by reason", "reason", safe(reason, "UNKNOWN")).increment();
    }
    public void recordHumanReviewRequest(String taskType) {
        regCounter("ai.agent.human.review.requests", "Human review requests by task type", "task_type", safe(taskType, "UNKNOWN")).increment();
    }

    public <T> CompletableFuture<T> recordChatResponseAsync(Supplier<CompletableFuture<T>> op) {
        Timer.Sample sample = Timer.start(meterRegistry);
        try { return op.get().whenComplete((r, t) -> sample.stop(chatResponseTimer)); }
        catch (Exception e) { sample.stop(chatResponseTimer); throw e; }
    }
}
