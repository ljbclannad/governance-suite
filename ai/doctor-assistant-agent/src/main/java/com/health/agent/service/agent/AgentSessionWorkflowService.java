package com.health.agent.service.agent;

import com.health.agent.model.AgentContext;
import com.health.agent.model.AgentResult;
import com.health.agent.model.Message;
import com.health.agent.model.PendingTask;
import com.health.agent.model.Step;
import com.lx.governance.agentplatform.model.*;
import com.lx.governance.agentplatform.runtime.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static com.health.agent.service.agent.PlatformMappingSupport.*;

@Service
public class AgentSessionWorkflowService implements ApprovalService<PendingTask, AgentApprovalResumeState> {
    private final RunStateMachine runStateMachine = new RunStateMachine();
    private final AgentSessionService sessionService;
    private final ApprovalRepository<PendingTask> approvalRepository;
    private final ApprovalResumeExecutor<AgentApprovalResumeState> approvalResumeExecutor;
    private final AgentAuditService agentAuditService;

    public AgentSessionWorkflowService(
            AgentSessionService sessionService, ApprovalRepository<PendingTask> approvalRepository,
            ApprovalResumeExecutor<AgentApprovalResumeState> approvalResumeExecutor, AgentAuditService agentAuditService) {
        this.sessionService = sessionService;
        this.approvalRepository = approvalRepository;
        this.approvalResumeExecutor = approvalResumeExecutor;
        this.agentAuditService = agentAuditService;
    }

    @Transactional
    public PendingTask pauseSessionForApproval(
            String sessionId, List<Step> history, List<Message> messages, AgentContext context,
            PendingTask pendingTask, String goal, AgentResult result, int totalSteps, long latencyMs) {
        approvalRepository.save(pendingTask);
        agentAuditService.recordPendingTaskCreated(pendingTask, goal);
        sessionService.pauseSession(sessionId, history, messages, context);
        agentAuditService.recordSessionResult(sessionId, pendingTask.getCustomerId(), pendingTask.getDoctorId(),
                goal, result, totalSteps, latencyMs);
        return pendingTask;
    }

    public SuspendedExecution describeSuspendedExecution(String workflowId, String goal, PendingTask t) {
        if (t == null) return null;
        return SuspendedExecution.builder().runId(t.getAgentSessionId()).workflowId(workflowId).goal(goal)
                .suspendedNodeType("wait_approval").status(RunStatus.WAITING_APPROVAL)
                .approvalTask(toApprovalTask(t)).suspendedAt(toEpochMillis(t.getCreatedAt())).build();
    }

    public ApprovalRequest describeApprovalRequest(String workflowId, String goal, PendingTask t) {
        if (t == null) return null;
        String taskGoal = goal != null && !goal.isBlank() ? goal : "当前运行任务";
        String tool = t.getToolName() != null ? t.getToolName() : "unknown_tool";
        return ApprovalRequest.builder()
                .approvalTaskId(t.getId() != null ? String.valueOf(t.getId()) : null)
                .runId(t.getAgentSessionId()).workflowId(workflowId)
                .title(t.getToolDescription() != null && !t.getToolDescription().isBlank() ? t.getToolDescription() : "待审批任务")
                .description(taskGoal + " 触发审批，请确认是否允许执行工具 " + tool)
                .reasonCode(resolveReasonCode(t.getToolName())).reasonDetail(t.getReason()).assigneeId(t.getDoctorId())
                .status(toApprovalStatus(t.getStatus()))
                .payload(Map.of("toolName", t.getToolName(), "toolDescription", t.getToolDescription(),
                        "inputJson", t.getInputJson() != null ? t.getInputJson() : ""))
                .slaPolicy(ApprovalSlaPolicy.builder().dueInMinutes(30).expireInMinutes(60)
                        .timeoutDecisionType(ApprovalDecisionType.EXPIRED)
                        .reminderPolicy(ApprovalReminderPolicy.builder()
                                .firstReminderAfterMinutes(10).repeatReminderEveryMinutes(10).maxReminderCount(3).build())
                        .build())
                .createdAt(toEpochMillis(t.getCreatedAt())).expireAt(toEpochMillis(t.getExpireAt())).build();
    }

    public AgentApprovalResumeState loadApprovedResumeState(String sessionId, Long approvedTaskId) {
        return loadApprovedResumeState(sessionId, approvedTaskId != null ? String.valueOf(approvedTaskId) : null);
    }

    public RunTransition describeResumeTransition(String sessionId, ApprovalStatus status) {
        return runStateMachine.transition(sessionId, RunStatus.WAITING_APPROVAL,
                status == ApprovalStatus.REJECTED ? RunTransitionTrigger.APPROVAL_REJECTED_RESUME : RunTransitionTrigger.APPROVAL_APPROVED_RESUME,
                status != null ? status.name().toLowerCase() : "approved");
    }

    public RunTransition describeRetryTransition(String sessionId, RunStatus cur, String reason) {
        return runStateMachine.transition(sessionId, cur, RunTransitionTrigger.RETRY, reason);
    }

    public RunTransition describeFailureTransition(String sessionId, String reason) {
        return runStateMachine.transition(sessionId, RunStatus.RUNNING, RunTransitionTrigger.FAIL, reason);
    }

    public RunTransition describeDegradedTransition(String sessionId, String reason) {
        return runStateMachine.transition(sessionId, RunStatus.RUNNING, RunTransitionTrigger.FALLBACK_TO_DIRECT_CHAT, reason);
    }

    @Override
    public AgentApprovalResumeState loadApprovedResumeState(String sessionId, String approvalTaskId) {
        return approvalResumeExecutor.loadApprovedResumeState(sessionId, approvalTaskId);
    }

    @Transactional
    public void completeSession(String sessionId, String customerId, String doctorId, String goal,
                                List<Step> history, AgentContext context, AgentResult result, int totalSteps, long latencyMs) {
        sessionService.completeSession(sessionId, history, context);
        agentAuditService.recordSessionResult(sessionId, customerId, doctorId, goal, result, totalSteps, latencyMs);
    }

    @Transactional
    public void failSession(String sessionId, String customerId, String doctorId, String goal,
                            String errorMessage, AgentResult result, int totalSteps, long latencyMs) {
        sessionService.failSession(sessionId, errorMessage);
        agentAuditService.recordSessionResult(sessionId, customerId, doctorId, goal, result, totalSteps, latencyMs);
    }

    private ApprovalReasonCode resolveReasonCode(String tool) {
        if ("patient_follow_up_review".equals(tool)) return ApprovalReasonCode.PATIENT_TASK_HUMAN_REVIEW;
        if (tool != null && (tool.contains("prescription") || tool.contains("medication"))) return ApprovalReasonCode.PRESCRIPTION_CHANGE_REVIEW;
        if (tool != null && (tool.contains("diagnosis") || tool.contains("triage"))) return ApprovalReasonCode.DIAGNOSIS_SENSITIVE_REVIEW;
        return ApprovalReasonCode.HIGH_RISK_TOOL_CALL;
    }
}
