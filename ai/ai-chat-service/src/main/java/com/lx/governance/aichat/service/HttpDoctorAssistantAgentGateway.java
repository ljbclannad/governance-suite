package com.lx.governance.aichat.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lx.governance.aichat.dto.DoctorAssistantTaskRequest;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.StreamEvent;
import com.lx.governance.aichat.exception.AiServiceException;
import com.lx.governance.aichat.exception.ErrorCode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Schedulers;

@Slf4j
@Component
public class HttpDoctorAssistantAgentGateway implements DoctorAssistantAgentGateway {
    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final DoctorAssistantAgentEndpoint endpoint;
    private final Duration timeout;
    private final HttpClient httpClient;
    private final String serviceToken;

    public HttpDoctorAssistantAgentGateway(@Qualifier("doctorAssistantAgentRestClient") RestClient restClient,
            ObjectMapper objectMapper, @Value("${ai-chat.agent.enabled:false}") boolean enabled,
            DoctorAssistantAgentEndpoint endpoint, @Value("${ai-chat.agent.timeout-ms:15000}") int timeoutMs,
            @Value("${ai-chat.follow-up-reminder.service-token:}") String serviceToken) {
        this.restClient = restClient;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.endpoint = endpoint;
        this.timeout = Duration.ofMillis(timeoutMs);
        this.serviceToken = serviceToken;
        this.httpClient = HttpClient.newBuilder().connectTimeout(this.timeout).build();
    }

    @Override
    public DoctorAssistantTaskResponse analyzePatientTask(DoctorAssistantTaskRequest req) {
        if (!enabled) throw new AiServiceException(ErrorCode.AI_API_ERROR, "doctor-assistant-agent 未启用");
        String corrId = req != null ? req.getCorrelationId() : null;
        log.info("开始调用 doctor-assistant-agent - taskType: {}, conversationId: {}, correlationId: {}",
                req != null ? req.getTaskType() : null, req != null ? req.getConversationId() : null, corrId);
        try {
            DoctorAssistantTaskResponse res = restClient.post().uri(endpoint.resolve("/api/patient-tasks/analyze"))
                    .header("X-Follow-Up-Token", serviceToken).body(req).retrieve().body(DoctorAssistantTaskResponse.class);
            if (res == null) throw new AiServiceException(ErrorCode.AI_API_ERROR, "doctor-assistant-agent 返回为空");
            log.info("doctor-assistant-agent 调用完成 - taskType: {}, status: {}, executionPath: {}, agentExecutionStatus: {}, fallbackReason: {}, needsHumanReview: {}, agentSessionId: {}, correlationId: {}",
                    res.getTaskType(), res.getStatus(), res.getExecutionPath(), res.getAgentExecutionStatus(),
                    res.getFallbackReason(), res.getNeedsHumanReview(), res.getAgentSessionId(), corrId);
            return res;
        } catch (Exception e) { throw new AiServiceException(ErrorCode.AI_API_ERROR, "doctor-assistant-agent 调用失败: " + e.getMessage()); }
    }

    @Override
    public Flux<StreamEvent> analyzePatientTaskStream(DoctorAssistantTaskRequest req) {
        if (!enabled) return Flux.error(new AiServiceException(ErrorCode.AI_API_ERROR, "doctor-assistant-agent 未启用"));
        log.info("开始流式调用 doctor-assistant-agent - taskType: {}, conversationId: {}, correlationId: {}",
                req != null ? req.getTaskType() : null, req != null ? req.getConversationId() : null, req != null ? req.getCorrelationId() : null);
        return Flux.<StreamEvent>create(sink -> streamRemote(req, sink)).subscribeOn(Schedulers.boundedElastic()).timeout(timeout);
    }

    private void streamRemote(DoctorAssistantTaskRequest req, FluxSink<StreamEvent> sink) {
        HttpRequest httpReq;
        try {
            httpReq = HttpRequest.newBuilder().uri(endpoint.resolve("/api/patient-tasks/analyze/stream")).timeout(timeout)
                    .header("Content-Type", "application/json").header("X-Follow-Up-Token", serviceToken)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(req))).build();
        } catch (Exception e) {
            sink.error(new AiServiceException(ErrorCode.AI_API_ERROR, "构造 doctor-assistant-agent 流式请求失败: " + e.getMessage()));
            return;
        }
        try {
            var pending = httpClient.sendAsync(httpReq, HttpResponse.BodyHandlers.ofInputStream());
            var active = new AtomicReference<InputStream>();
            sink.onCancel(() -> {
                pending.cancel(true);
                if (active.get() != null) try { active.get().close(); } catch (IOException ex) { log.debug("取消流式读取时连接已关闭", ex); }
            });
            HttpResponse<InputStream> response = pending.join();
            try (InputStream body = response.body();
                    BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                active.set(body);
                if (sink.isCancelled()) return;
                if (response.statusCode() != 200) throw new IOException("医生助手流式服务响应异常");
                String line, eventName = null;
                StringBuilder buf = new StringBuilder();
                while (!sink.isCancelled() && (line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        if (emitRemoteEvent(req, eventName, buf, sink)) { sink.complete(); return; }
                        eventName = null; buf.setLength(0);
                    } else if (line.startsWith("event:")) eventName = line.substring(6).trim();
                    else if (line.startsWith("data:")) { if (!buf.isEmpty()) buf.append('\n'); buf.append(line.substring(5).trim()); }
                }
                if (!sink.isCancelled()) {
                    if (!emitRemoteEvent(req, eventName, buf, sink)) throw new IOException("医生助手未返回最终结果");
                    sink.complete();
                }
            }
        } catch (Exception e) {
            if (!sink.isCancelled()) sink.error(new AiServiceException(ErrorCode.AI_API_ERROR, "doctor-assistant-agent 流式调用失败: " + e.getMessage()));
        }
    }

    private boolean emitRemoteEvent(DoctorAssistantTaskRequest req, String eventName, StringBuilder buf, FluxSink<StreamEvent> sink) {
        if (sink == null || sink.isCancelled() || buf == null || buf.isEmpty()) return false;
        try {
            JsonNode root = objectMapper.readTree(buf.toString());
            String type = root.path("type").asText();
            if (type == null || type.isBlank()) type = eventName != null ? eventName.toUpperCase() : "UNKNOWN";
            mapRemoteEvent(req, type, root.get("data")).stream().filter(ev -> ev != null && !sink.isCancelled()).forEach(sink::next);
            return "TASK_RESULT".equals(type);
        } catch (Exception e) { throw new IllegalStateException("医生助手事件格式无效", e); }
    }

    private List<StreamEvent> mapRemoteEvent(DoctorAssistantTaskRequest req, String remoteType, JsonNode data) {
        return switch (remoteType) {
            case "SUBAGENT_STARTED" -> List.of(StreamEvent.status("agent", "正在分析你的问题", null));
            case "FINAL_ANSWER" -> List.of(StreamEvent.status("agent", "正在整理回复", null));
            case "TASK_RESULT" -> taskResultEvents(req, data);
            default -> List.of();
        };
    }

    private List<StreamEvent> taskResultEvents(DoctorAssistantTaskRequest req, JsonNode dataNode) {
        List<StreamEvent> events = new ArrayList<>();
        DoctorAssistantTaskResponse res = objectMapper.convertValue(dataNode, DoctorAssistantTaskResponse.class);
        StreamEvent ev = StreamEvent.status("result", "分析已结束", null);
        ev.setEvaluationTaskResponse(res);
        events.add(ev);
        if (res.getPatientVisibleEvidence() != null && !res.getPatientVisibleEvidence().isEmpty()) {
            events.add(StreamEvent.status("evidence", "已附带患者可见证据卡片",
                    Map.of("items", res.getPatientVisibleEvidence(), "count", res.getPatientVisibleEvidence().size())));
        }
        if (res.getPatientSafeReply() != null && !res.getPatientSafeReply().isBlank()) {
            events.add(StreamEvent.content(res.getPatientSafeReply()));
            events.add(StreamEvent.done(req.getConversationId(), null));
        } else { events.add(StreamEvent.error("本轮分析未能完成，请稍后再试。", 3002)); }
        return events;
    }
}
