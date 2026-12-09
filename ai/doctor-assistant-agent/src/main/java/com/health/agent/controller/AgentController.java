package com.health.agent.controller;

import com.health.agent.dto.agent.AgentExecutionCommand;
import com.health.agent.engine.ReActAgentEngine;
import com.health.agent.exception.AgentException;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.AgentResult;
import com.health.agent.model.AgentSession;
import com.health.agent.model.AgentStreamEvent;
import com.health.agent.model.PendingTask;
import com.health.agent.service.agent.AgentSessionService;
import com.health.agent.service.agent.DoctorRunResumeService;
import com.health.agent.service.agent.HighRiskFollowUpService;
import com.health.agent.service.agent.PendingTaskService;
import com.lx.governance.agentplatform.model.ResumeRunRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

@Slf4j
@RestController
@RequestMapping("/api/agent")
@Tag(name = "Agent 执行", description = "ReAct Agent 执行和会话管理接口")
public class AgentController {
    @Autowired private ReActAgentEngine agentEngine;
    @Autowired private AgentSessionService sessionService;
    @Autowired private PendingTaskService taskService;
    @Autowired private DoctorRunResumeService doctorRunResumeService;
    @Autowired private HighRiskFollowUpService reminders;
    @Autowired private AgentMetrics agentMetrics;
    @Autowired private AgentAccessGuard accessGuard;
    @Autowired @Qualifier("agentStreamExecutor") private ExecutorService streamExecutor;
    @Value("${agent.sse.timeout-millis:120000}") private long sseTimeoutMillis;

    @Operation(summary = "执行 Agent 任务", description = "启动一个新的 Agent 会话并通过 SSE 输出执行轨迹")
    @ResponseStatus(HttpStatus.OK)
    @PostMapping(value = "/execute", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter execute(@Valid @RequestBody AgentExecuteRequest request) {
        AgentExecutionCommand command = request.toExecutionCommand();
        log.info("收到Agent执行请求: goal={}, customerId={}", command.getGoal(), command.getCustomerId());
        return startStream(command.getDoctorId(),
                sink -> agentEngine.executeStream(command.getGoal(), command.getCustomerId(), command.getDoctorId(), sink));
    }

    @Operation(summary = "恢复 Agent 执行", description = "在医生确认高风险操作后恢复 Agent 执行")
    @PostMapping(value = "/resume", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter resume(@Valid @RequestBody AgentResumeRequest request) {
        log.info("恢复Agent执行: sessionId={}, taskId={}", request.getSessionId(), request.getApprovedTaskId());
        ResumeRunRequest resumeReq = doctorRunResumeService.prepareResume(request.getSessionId(), request.getApprovedTaskId());
        AgentSession session = sessionService.getById(resumeReq.getRunId());
        return startStream(session.getDoctorId(),
                sink -> agentEngine.resumeStream(resumeReq.getRunId(), Long.valueOf(resumeReq.getApprovalTaskId()), sink));
    }

    private SseEmitter startStream(String doctorId, Consumer<Consumer<AgentStreamEvent>> runner) {
        // 先申请医生侧 SSE 连接与限流许可，并在完成/超时/出错时确保释放许可与取消异步任务
        AgentAccessGuard.AccessPermit permit = accessGuard.acquire(doctorId, true);
        AtomicReference<CompletableFuture<?>> futureRef = new AtomicReference<>();
        SseEmitter emitter = new SseEmitter(sseTimeoutMillis);
        emitter.onCompletion(() -> cleanupStream(permit, futureRef, false));
        emitter.onTimeout(() -> { cleanupStream(permit, futureRef, true); emitter.complete(); });
        emitter.onError(e -> cleanupStream(permit, futureRef, true));
        try {
            // 异步执行引擎流式逻辑并将每帧 AgentStreamEvent 转为同名小写 SSE 事件发送
            futureRef.set(CompletableFuture.runAsync(() -> {
                try {
                    runner.accept(ev -> sendEvent(emitter, ev.getType().name().toLowerCase(), ev));
                    emitter.complete();
                } catch (Exception e) {
                    log.error("Agent流式输出异常", e);
                    emitter.completeWithError(e);
                }
            }, streamExecutor));
        } catch (RejectedExecutionException e) {
            // 线程池提交被拒绝时立即归还许可，避免泄漏信号量配额
            permit.release();
            throw new AgentException("AGENT_STREAM_EXECUTOR_REJECTED: 当前 Agent 流式执行线程池已饱和", e);
        }
        return emitter;
    }

    private void cleanupStream(AgentAccessGuard.AccessPermit permit, AtomicReference<CompletableFuture<?>> futureRef, boolean cancel) {
        permit.release();
        CompletableFuture<?> future = futureRef.get();
        if (cancel && future != null) future.cancel(true);
    }

    @Operation(summary = "查询会话详情", description = "根据会话 ID 查询完整的会话信息，包括执行历史、当前状态、消息记录等")
    @GetMapping("/sessions/{sessionId}")
    public ResponseEntity<AgentSession> getSession(HttpServletRequest caller, @PathVariable String sessionId) {
        log.info("查询会话: sessionId={}", sessionId);
        AgentSession session = sessionService.getById(sessionId);
        if (session == null) return ResponseEntity.notFound().build();
        return canReadSession(session, caller) ? ResponseEntity.ok(session) : ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    @Operation(summary = "查询医生的会话列表", description = "查询指定医生的会话列表")
    @GetMapping("/sessions")
    public ResponseEntity<List<AgentSession>> listSessions(HttpServletRequest caller,
                                                           @RequestParam String doctorId,
                                                           @RequestParam(required = false) String status) {
        log.info("查询医生的会话列表: doctorId={}, status={}", doctorId, status);
        return ResponseEntity.ok(sessionService.listPendingByDoctor(doctorId).stream()
                .filter(s -> canReadSession(s, caller)).toList());
    }

    @Operation(summary = "查询患者的会话历史", description = "查询指定患者的历史会话记录，按时间倒序返回")
    @GetMapping("/sessions/customer/{customerId}")
    public ResponseEntity<List<AgentSession>> listCustomerSessions(HttpServletRequest caller,
                                                                   @PathVariable String customerId,
                                                                   @RequestParam(defaultValue = "10") int limit) {
        log.info("查询患者的会话历史: customerId={}, limit={}", customerId, limit);
        return ResponseEntity.ok(sessionService.listByCustomer(customerId, limit).stream()
                .filter(s -> canReadSession(s, caller)).toList());
    }

    @Operation(summary = "查询待确认任务详情", description = "根据任务 ID 查询待确认任务的详细信息")
    @GetMapping("/pending-tasks/{taskId}")
    public ResponseEntity<PendingTask> getTask(HttpServletRequest caller, @PathVariable Long taskId) {
        log.info("查询待确认任务: taskId={}", taskId);
        PendingTask task = taskService.getById(taskId);
        if (task == null) return ResponseEntity.notFound().build();
        return canReadTask(task, caller) ? ResponseEntity.ok(task) : ResponseEntity.status(HttpStatus.FORBIDDEN).build();
    }

    private boolean canReadSession(AgentSession session, HttpServletRequest caller) {
        if (!HighRiskFollowUpService.TITLE.equals(session.getGoal()) || isAssignedDoctor(session.getDoctorId(), caller)) {
            return true;
        }
        return taskService.listBySession(session.getId()).stream()
                .noneMatch(t -> HighRiskFollowUpService.TOOL.equals(t.getToolName()));
    }

    private boolean isAssignedDoctor(String doctorId, HttpServletRequest caller) {
        return caller.getUserPrincipal() != null && caller.isUserInRole("DOCTOR")
                && caller.getUserPrincipal().getName().equals(doctorId);
    }

    private boolean canReadTask(PendingTask task, HttpServletRequest caller) {
        return !HighRiskFollowUpService.TOOL.equals(task.getToolName()) || isAssignedDoctor(task.getDoctorId(), caller);
    }

    private void sendEvent(SseEmitter emitter, String eventName, Object payload) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(payload));
        } catch (Exception e) {
            throw new RuntimeException("发送SSE事件失败", e);
        }
    }

    @Operation(summary = "查询医生的待确认任务列表", description = "查询指定医生的所有待确认任务")
    @GetMapping("/pending-tasks")
    public ResponseEntity<List<PendingTask>> listPendingTasks(HttpServletRequest caller, @RequestParam String doctorId) {
        log.info("查询医生的待确认任务: doctorId={}", doctorId);
        return ResponseEntity.ok(taskService.listPendingByDoctor(doctorId).stream()
                .filter(t -> canReadTask(t, caller)).toList());
    }

    @Operation(summary = "查询会话的待确认任务列表", description = "查询指定会话的所有待确认任务")
    @GetMapping("/sessions/{sessionId}/pending-tasks")
    public ResponseEntity<List<PendingTask>> listSessionTasks(HttpServletRequest caller, @PathVariable String sessionId) {
        log.info("查询会话的待确认任务: sessionId={}", sessionId);
        return ResponseEntity.ok(taskService.listBySession(sessionId).stream()
                .filter(t -> canReadTask(t, caller)).toList());
    }

    @Operation(summary = "批准任务", description = "医生批准高风险操作任务，之后调用 /api/agent/resume 恢复执行")
    @PostMapping("/pending-tasks/{taskId}/approve")
    public ResponseEntity<TaskApprovalResponse> approveTask(HttpServletRequest caller,
                                                            @PathVariable Long taskId, @RequestBody TaskApprovalRequest request) {
        return decideTask(caller, taskId, request, true);
    }

    @Operation(summary = "拒绝任务", description = "医生拒绝高风险操作任务，之后调用 /api/agent/resume 跳过继续")
    @PostMapping("/pending-tasks/{taskId}/reject")
    public ResponseEntity<TaskApprovalResponse> rejectTask(HttpServletRequest caller,
                                                           @PathVariable Long taskId, @RequestBody TaskApprovalRequest request) {
        return decideTask(caller, taskId, request, false);
    }

    private ResponseEntity<TaskApprovalResponse> decideTask(HttpServletRequest caller, Long taskId,
                                                            TaskApprovalRequest request, boolean approve) {
        PendingTask task = taskService.getById(taskId);
        String msg;
        if (task != null && HighRiskFollowUpService.TOOL.equals(task.getToolName())) {
            reminders.review(taskId, FollowUpReminderController.identity(caller, "DOCTOR"), approve, request.getReviewComment());
            msg = approve ? "随访提醒已投递至患者站内收件箱" : "随访提醒已拒绝";
        } else {
            if (approve) doctorRunResumeService.approveTask(taskId, request.getReviewComment());
            else doctorRunResumeService.rejectTask(taskId, request.getReviewComment());
            agentMetrics.recordApprovalDecision(approve ? "approved" : "rejected", "pending_task");
            msg = approve ? "任务已批准" : "任务已拒绝";
        }
        return ResponseEntity.ok(TaskApprovalResponse.builder().success(true).taskId(taskId).message(msg).build());
    }

    @Data
    public static class AgentExecuteRequest {
        @NotBlank(message = "goal 不能为空") private String goal;
        @NotBlank(message = "customerId 不能为空") private String customerId;
        @NotBlank(message = "doctorId 不能为空") private String doctorId;

        public AgentExecutionCommand toExecutionCommand() {
            return AgentExecutionCommand.builder().goal(goal).customerId(customerId).doctorId(doctorId).build();
        }
    }

    @Data
    public static class AgentResumeRequest {
        @NotBlank(message = "sessionId 不能为空") private String sessionId;
        @NotNull(message = "approvedTaskId 不能为空") private Long approvedTaskId;
    }

    @Data
    public static class TaskApprovalRequest {
        private String reviewComment;
    }

    @Data
    @Builder
    public static class TaskApprovalResponse {
        private boolean success;
        private String message;
        private Long taskId;
    }
}
