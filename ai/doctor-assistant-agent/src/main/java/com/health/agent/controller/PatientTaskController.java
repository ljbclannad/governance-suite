package com.health.agent.controller;

import com.health.agent.config.FollowUpReminderProperties;
import com.health.agent.dto.patient.DoctorAssistantTaskRequest;
import com.health.agent.dto.patient.DoctorAssistantTaskResponse;
import com.health.agent.dto.patient.DoctorAssistantTaskStatus;
import com.health.agent.exception.AgentException;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.AgentStreamEvent;
import com.health.agent.model.AgentStreamEventType;
import com.health.agent.service.agent.PatientTaskAgentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

@Slf4j
@RestController
@RequestMapping("/api/patient-tasks")
@Tag(name = "患者任务分析", description = "患者来源任务分析接口")
public class PatientTaskController {
    private final PatientTaskAgentService patientTaskAgentService;
    private final ExecutorService streamExecutor;
    private final AgentAccessGuard accessGuard;
    private final AgentMetrics agentMetrics;
    private final FollowUpReminderProperties assignments;
    private final PatientTaskServiceAuth auth;

    public PatientTaskController(
            PatientTaskAgentService patientTaskAgentService,
            @Qualifier("patientTaskStreamExecutor") ExecutorService streamExecutor,
            AgentAccessGuard accessGuard, AgentMetrics agentMetrics,
            FollowUpReminderProperties assignments, PatientTaskServiceAuth auth) {
        this.patientTaskAgentService = patientTaskAgentService;
        this.streamExecutor = streamExecutor;
        this.accessGuard = accessGuard;
        this.agentMetrics = agentMetrics;
        this.assignments = assignments;
        this.auth = auth;
    }

    @Operation(summary = "分析患者来源任务", description = "接收患者对话侧触发的任务分析请求，结合患者消息、上下文快照和约束生成医生助手任务分析结果。")
    @PostMapping("/analyze")
    public ResponseEntity<DoctorAssistantTaskResponse> analyze(
            @Valid @RequestBody DoctorAssistantTaskRequest request,
            @RequestHeader(value = "X-Follow-Up-Token", defaultValue = "") String token) {
        auth.require(token);
        if (!bindDoctor(request)) return ResponseEntity.ok(unassigned(request));
        log.info("收到患者来源任务分析请求 - taskType: {}, conversationId: {}, correlationId: {}",
                request.getTaskType(), request.getConversationId(), request.getCorrelationId());
        try (AgentAccessGuard.AccessPermit permit = accessGuard.acquirePatientTask(request.getCustomerId())) {
            return ResponseEntity.ok(patientTaskAgentService.analyze(request));
        } catch (AgentException e) {
            DoctorAssistantTaskResponse fb = fallbackOrNull(request, "patient_task", summarizeReason(e.getMessage()),
                    "PATIENT_TASK_ENTRY_REJECTED", e.getMessage());
            if (fb != null) return ResponseEntity.ok(fb);
            throw e;
        }
    }

    @PostMapping(value = "/analyze/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter analyzeStream(
            @Valid @RequestBody DoctorAssistantTaskRequest request,
            @RequestHeader(value = "X-Follow-Up-Token", defaultValue = "") String token) {
        // 步骤 1：校验服务间调用 Token（仅允许 ai-chat-service 调用）
        auth.require(token);
        log.info("收到患者来源任务流式分析请求 - taskType: {}, conversationId: {}, correlationId: {}",
                request.getTaskType(), request.getConversationId(), request.getCorrelationId());
        SseEmitter emitter = new SseEmitter(120000L);
        // 步骤 2：检查该患者是否已分配责任医生，未分配则返回 SKIPPED 兜底结果后结束 SSE
        if (!bindDoctor(request)) {
            emitFallbackAndComplete(emitter, unassigned(request));
            return emitter;
        }
        // 步骤 3：申请并发与限流许可；超限时按 constraints 决定回退直聊兜底或抛异常拒绝
        AgentAccessGuard.AccessPermit permit;
        try {
            permit = accessGuard.acquirePatientTask(request.getCustomerId());
        } catch (AgentException e) {
            DoctorAssistantTaskResponse fb = fallbackOrNull(request, "patient_task_stream", summarizeReason(e.getMessage()),
                    "PATIENT_TASK_ENTRY_REJECTED", e.getMessage());
            if (fb != null) { emitFallbackAndComplete(emitter, fb); return emitter; }
            throw e;
        }
        // 步骤 4：提交至患者任务流式线程池异步执行，结束/异常时释放许可，线程池满时按兜底策略处理
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    patientTaskAgentService.analyzeStream(request, event -> sendEvent(emitter, event));
                    emitter.complete();
                } catch (Exception e) {
                    log.error("患者来源任务流式分析失败 - conversationId: {}, correlationId: {}",
                            request.getConversationId(), request.getCorrelationId(), e);
                    emitter.completeWithError(e);
                } finally {
                    permit.release();
                }
            }, streamExecutor);
        } catch (RejectedExecutionException e) {
            permit.release();
            DoctorAssistantTaskResponse fb = fallbackOrNull(request, "patient_task_stream",
                    "PATIENT_TASK_STREAM_EXECUTOR_REJECTED", "PATIENT_TASK_STREAM_EXECUTOR_REJECTED", "患者任务流式线程池已饱和");
            if (fb != null) { emitFallbackAndComplete(emitter, fb); return emitter; }
            throw new AgentException("PATIENT_TASK_STREAM_EXECUTOR_REJECTED: 患者任务流式线程池已饱和", e);
        }
        return emitter;
    }

    private DoctorAssistantTaskResponse fallbackOrNull(DoctorAssistantTaskRequest req, String entry, String metricReason,
                                                       String code, String msg) {
        boolean allow = req != null && req.getConstraints() != null
                && Boolean.TRUE.equals(req.getConstraints().getFallbackToDirectChatOnFailure());
        agentMetrics.recordEntryRejected(entry, metricReason, allow ? "fallback" : "reject");
        return allow ? patientTaskAgentService.buildEntryRejectedResponse(req, code, msg) : null;
    }

    private boolean bindDoctor(DoctorAssistantTaskRequest request) {
        String doctor = assignments.assignedDoctor(request.getCustomerId());
        if (doctor == null || doctor.isBlank()) return false;
        request.setDoctorId(doctor);
        if (request.getPlatformContext() != null) {
            request.setPlatformContext(request.getPlatformContext().toBuilder().doctorId(doctor).build());
        }
        return true;
    }

    private DoctorAssistantTaskResponse unassigned(DoctorAssistantTaskRequest request) {
        return DoctorAssistantTaskResponse.builder().status(DoctorAssistantTaskStatus.SKIPPED)
                .taskType(request.getTaskType()).conversationId(request.getConversationId())
                .correlationId(request.getCorrelationId()).fallbackReason("DOCTOR_NOT_ASSIGNED")
                .patientSafeReply("当前尚未分配责任医生，本轮未创建复核任务，请直接联系医生。")
                .needsHumanReview(false).build();
    }

    private String summarizeReason(String message) {
        if (message == null || message.isBlank()) return "unknown";
        int idx = message.indexOf(':');
        return idx > 0 ? message.substring(0, idx).trim() : message.trim();
    }

    private void emitFallbackAndComplete(SseEmitter emitter, DoctorAssistantTaskResponse response) {
        try {
            sendEvent(emitter, AgentStreamEvent.builder()
                    .sessionId(response != null ? response.getAgentSessionId() : null)
                    .step(0).type(AgentStreamEventType.TASK_RESULT).data(response)
                    .timestamp(LocalDateTime.now()).build());
            emitter.complete();
        } catch (Exception e) {
            emitter.completeWithError(e);
        }
    }

    private void sendEvent(SseEmitter emitter, AgentStreamEvent event) {
        if (emitter == null || event == null) return;
        try {
            emitter.send(SseEmitter.event().name(event.getType().name().toLowerCase()).data(event));
        } catch (IOException e) {
            throw new IllegalStateException("发送患者任务 SSE 事件失败", e);
        }
    }
}
