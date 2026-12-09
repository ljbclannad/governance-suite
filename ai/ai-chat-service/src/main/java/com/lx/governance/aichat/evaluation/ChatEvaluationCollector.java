package com.lx.governance.aichat.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.ChatResponse;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StreamEvent;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.stream.StreamResponseAccumulator;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

@Service
public class ChatEvaluationCollector {
    private final EvaluationCaptureProperties properties;
    private final ObjectMapper mapper;
    private final EvaluationCaptureTransport transport;
    private final MeterRegistry metrics;
    private final Executor executor;

    @Autowired
    public ChatEvaluationCollector(EvaluationCaptureProperties p, ObjectMapper mapper,
            EvaluationCaptureTransport transport, MeterRegistry metrics) {
        this(p, mapper, transport, metrics, new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, p.getQueueCapacity())), r -> {
                    Thread t = new Thread(r, "evaluation-capture");
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy()));
    }

    ChatEvaluationCollector(EvaluationCaptureProperties properties, ObjectMapper mapper,
            EvaluationCaptureTransport transport, MeterRegistry metrics, Executor executor) {
        this.properties = properties;
        this.mapper = mapper;
        this.transport = transport;
        this.metrics = metrics;
        this.executor = executor;
        if (properties.isEnabled()) {
            if (properties.getHashKey().length() < 16 || properties.getTimeoutMs() < 100 || properties.getTimeoutMs() > 10000
                    || properties.getMaxAttempts() < 1 || properties.getMaxAttempts() > 3
                    || properties.getMaxTextLength() < 100 || properties.getMaxPayloadBytes() < 1024
                    || properties.getMaxPayloadBytes() > 1048576 || properties.getQueueCapacity() < 1
                    || properties.getQueueCapacity() > 1024) {
                throw new IllegalArgumentException("评测采集配置无效：需要至少16字符摘要密钥，并配置有限超时、重试、队列及载荷大小");
            }
            validateBase(properties.getBaseUrl());
            validateBase(properties.getAgentBaseUrl());
        }
    }

    public void begin(ChatRequest request) {
        try {
            request.setEvaluationCaptureContext(null);
            if (!properties.isEnabled() || request.getEvaluation() == null) return;
            EvaluationBinding b = request.getEvaluation();
            if (!validId(b.batchId()) || !validId(b.caseId()) || b.trial() < 1 || b.trial() > 10) { count("invalid_binding"); return; }
            CaptureSanitizer sanitizer = new CaptureSanitizer(mapper, properties, request);
            ObjectNode output = mapper.createObjectNode();
            output.putObject("capture").put("inputTruncated", sanitizer.truncated());
            request.setEvaluationCaptureContext(new EvaluationCaptureContext(b,
                    mapper.createObjectNode().put("message", sanitizer.text(request.getMessage())), output));
            count("started");
        } catch (Exception ignored) { count("snapshot_failed"); }
    }

    public void context(ChatRequest req, SessionContext ctx, TaskTriggerDecision decision) {
        snapshot(req, c -> {
            c.output.set("context", select(mapper.valueToTree(ctx), "userIntent", "complexity",
                    "conversationPhase", "messageCount", "contextVersion", "currentTopic", "pendingQuestions", "recentSummaries"));
            c.output.set("routing", mapper.valueToTree(decision));
        });
    }

    public void agent(ChatRequest req, DoctorAssistantTaskResponse res) {
        if (res == null) return;
        snapshot(req, c -> {
            c.runId = res.getTraceContext() == null ? null : res.getTraceContext().getRunId();
            c.output.set("agentResponse", select(mapper.valueToTree(res), "status", "taskType", "patientSafeReply",
                    "patientVisibleEvidence", "structuredResult", "executionPath", "agentExecutionStatus", "fallbackReason", "needsHumanReview"));
        });
    }

    public void event(ChatRequest req, StreamEvent event) {
        if (event == null || event.getType() != StreamEvent.EventType.STATUS) return;
        if (event.getEvaluationTaskResponse() != null) { agent(req, event.getEvaluationTaskResponse()); return; }
        if (event.getDetails() == null) return;
        snapshot(req, c -> {
            JsonNode details = mapper.valueToTree(event.getDetails());
            if (details.path("runId").isTextual()) c.runId = details.path("runId").asText();
            if ("result".equals(event.getStage())) {
                ObjectNode res = select(details, "executionPath", "needsHumanReview", "fallbackReason", "patientVisibleEvidence");
                if (details.has("taskStatus")) res.set("status", details.get("taskStatus"));
                c.output.set("agentResponse", res);
            }
        });
    }

    public void complete(ChatRequest req, ChatResponse res, Throwable err) {
        try {
            String failure = err != null || res == null || !Boolean.TRUE.equals(res.getSuccess()) ? "CHAT_FAILED" : null;
            finish(req, select(mapper.valueToTree(res), "success", "message", "patientVisibleEvidence"), null, failure, "SYNC");
        } catch (Exception ignored) { count("snapshot_failed"); }
    }

    public void completeStream(ChatRequest req, StreamResponseAccumulator acc, String signal) {
        try {
            String err = "cancel".equalsIgnoreCase(signal) ? "STREAM_CANCELLED"
                    : acc.hasError() ? "STREAM_FAILED" : !acc.isCompleted() ? "STREAM_INCOMPLETE" : null;
            ObjectNode res = mapper.createObjectNode().put("success", err == null).put("message", acc.getFullContent());
            Long tokens = acc.getTokenUsage() == null || acc.getTokenUsage().getTotalTokens() == null
                    ? null : acc.getTokenUsage().getTotalTokens().longValue();
            finish(req, res, tokens, err, "STREAM");
        } catch (Exception ignored) { count("snapshot_failed"); }
    }

    private void finish(ChatRequest request, JsonNode response, Long tokens, String error, String mode) {
        EvaluationCaptureContext cap = request.getEvaluationCaptureContext();
        if (cap == null || !cap.completed.compareAndSet(false, true)) return;
        CaptureSanitizer sanitizer = new CaptureSanitizer(mapper, properties, request);
        ObjectNode output;
        String runId;
        synchronized (cap) { output = cap.output.deepCopy(); runId = cap.runId; }
        output.set("response", response);
        ObjectNode meta = (ObjectNode) output.get("capture");
        meta.put("mode", mode).put("requestIdHash", sanitizer.hash(request.getRequestId()))
                .put("conversationIdHash", sanitizer.hash(request.getConversationId()))
                .put("runIdHash", sanitizer.hash(runId));
        ObjectNode sanitized = (ObjectNode) sanitizer.tree(output);
        if (sanitizer.truncated() || meta.path("inputTruncated").asBoolean()) error = "CAPTURE_TRUNCATED";
        ObjectNode obs = mapper.createObjectNode().put("captureId", cap.captureId)
                .put("caseId", cap.binding.caseId()).put("trial", cap.binding.trial())
                .put("latencyMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cap.startedNanos));
        obs.set("input", cap.input.deepCopy());
        obs.set("output", sanitized);
        if (tokens == null || tokens < 0) obs.putNull("totalTokens"); else obs.put("totalTokens", tokens);
        obs.put("error", error);
        try { executor.execute(() -> deliver(cap.binding.batchId(), runId, obs, sanitizer)); count("queued"); }
        catch (Exception ignored) { count("queue_rejected"); }
    }

    private void deliver(String batchId, String runId, ObjectNode obs, CaptureSanitizer sanitizer) {
        try {
            ObjectNode output = (ObjectNode) obs.get("output");
            ObjectNode meta = (ObjectNode) output.get("capture");
            meta.put("replayStatus", "NOT_AVAILABLE");
            if (runId != null && !runId.isBlank()) {
                try {
                    JsonNode replay = transport.replay(runId);
                    if (replay == null || !replay.isObject() || !runId.equals(replay.path("runId").asText())) {
                        throw new IllegalStateException("回放关联不匹配");
                    }
                    output.set("replay", sanitizer.tree(replayProjection(replay)));
                    meta.put("replayStatus", "AVAILABLE");
                    if (sanitizer.truncated()) obs.put("error", "CAPTURE_TRUNCATED");
                } catch (Exception ignored) {
                    meta.put("replayStatus", "FAILED");
                    if (obs.path("error").isNull()) obs.put("error", "CAPTURE_REPLAY_FAILED");
                    count("replay_failed");
                }
            }
            for (int attempt = 1; attempt <= properties.getMaxAttempts(); attempt++) {
                try { transport.publish(batchId, obs); count("delivered"); return; }
                catch (HttpClientErrorException e) { count("delivery_failed"); return; }
                catch (Exception e) { if (attempt == properties.getMaxAttempts()) { count("delivery_failed"); return; } count("retry"); }
            }
        } catch (Exception ignored) { count("delivery_failed"); }
    }

    private ObjectNode replayProjection(JsonNode replay) {
        ObjectNode out = mapper.createObjectNode();
        out.set("run", select(replay.path("run"), "status", "runType", "startedAt", "endedAt"));
        out.set("outcome", select(replay.path("outcome"), "finalStatus", "outcomeLabel", "fallbackUsed",
                "manualReviewRequired", "evidenceSufficient", "toolErrorCount", "retryCount", "durationMs"));
        out.set("strategySnapshot", select(replay.path("strategySnapshot"), "promptVersion", "selectorVersion",
                "toolCatalogVersion", "memoryProfile", "timeoutMillis"));
        out.set("steps", projectArray(replay.path("steps"), "stepIndex", "nodeType", "nodeName", "status", "startedAt", "endedAt"));
        out.set("toolCalls", projectArray(replay.path("toolCalls"), "toolName", "status", "reason", "resultSummary"));
        out.set("approvalTasks", projectArray(replay.path("approvalTasks"), "taskName", "reason", "status"));
        return out;
    }

    private JsonNode projectArray(JsonNode src, String... fields) {
        if (!src.isArray()) return mapper.nullNode();
        var arr = mapper.createArrayNode();
        for (int i = 0; i < src.size() && i < 101; i++) arr.add(select(src.get(i), fields));
        return arr;
    }

    private ObjectNode select(JsonNode src, String... fields) {
        ObjectNode res = mapper.createObjectNode();
        if (src != null && src.isObject()) for (String f : fields) if (src.has(f)) res.set(f, src.get(f).deepCopy());
        return res;
    }

    private void snapshot(ChatRequest req, Consumer<EvaluationCaptureContext> action) {
        try {
            EvaluationCaptureContext cap = req.getEvaluationCaptureContext();
            if (cap != null && !cap.completed.get()) synchronized (cap) { action.accept(cap); }
        } catch (Exception ignored) { count("snapshot_failed"); }
    }

    private void count(String result) {
        try { metrics.counter("ai_chat_evaluation_capture_total", "result", result).increment(); } catch (Exception ignored) {}
    }

    private static boolean validId(String id) { return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,79}"); }

    private static void validateBase(String value) {
        URI uri = URI.create(value);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("评测采集目标必须为不含凭证、查询和片段的 HTTP(S) 地址");
        }
    }

    @PreDestroy
    public void close() { if (executor instanceof ThreadPoolExecutor pool) pool.shutdown(); }
}
