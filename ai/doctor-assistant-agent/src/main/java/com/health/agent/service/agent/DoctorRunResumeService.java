package com.health.agent.service.agent;

import com.health.agent.exception.AgentException;
import com.health.agent.model.AgentSession;
import com.health.agent.model.PendingTask;
import com.health.agent.model.TaskStatus;
import com.lx.governance.agentplatform.model.ApprovalDecision;
import com.lx.governance.agentplatform.model.ApprovalDecisionType;
import com.lx.governance.agentplatform.model.ResumeRunRequest;
import org.springframework.stereotype.Service;

import java.time.ZoneId;

@Service
public class DoctorRunResumeService {
    private final AgentSessionService sessionService;
    private final PendingTaskService pendingTaskService;

    public DoctorRunResumeService(AgentSessionService sessionService, PendingTaskService pendingTaskService) {
        this.sessionService = sessionService;
        this.pendingTaskService = pendingTaskService;
    }

    public ApprovalDecision approveTask(Long taskId, String reviewComment) {
        return decide(taskId, ApprovalDecisionType.APPROVED, reviewComment);
    }

    public ApprovalDecision rejectTask(Long taskId, String reviewComment) {
        return decide(taskId, ApprovalDecisionType.REJECTED, reviewComment);
    }

    private ApprovalDecision decide(Long taskId, ApprovalDecisionType decisionType, String reviewComment) {
        PendingTask task = decisionType == ApprovalDecisionType.APPROVED
                ? pendingTaskService.approve(taskId, reviewComment)
                : pendingTaskService.reject(taskId, reviewComment);
        if (task == null) throw new AgentException("任务不存在: " + taskId);
        return ApprovalDecision.builder()
                .approvalTaskId(task.getId() != null ? String.valueOf(task.getId()) : null)
                .runId(task.getAgentSessionId()).decisionType(decisionType)
                .operatorId(task.getDoctorId()).comment(reviewComment)
                .decidedAt(task.getReviewedAt() != null
                        ? task.getReviewedAt().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                        : System.currentTimeMillis())
                .build();
    }

    public ResumeRunRequest prepareResume(String sessionId, Long approvalTaskId) {
        AgentSession session = sessionService.getById(sessionId);
        if (session == null) throw new AgentException("会话不存在: " + sessionId);
        PendingTask task = pendingTaskService.getById(approvalTaskId);
        if (task == null) throw new AgentException("任务不存在: " + approvalTaskId);
        if (!sessionId.equals(task.getAgentSessionId())) throw new AgentException("任务不属于该会话");
        if (HighRiskFollowUpService.TOOL.equals(task.getToolName())) {
            throw new AgentException("随访提醒在审批事务中完成处理，无需恢复模型执行");
        }
        ApprovalDecisionType decisionType = TaskStatus.APPROVED.name().equals(task.getStatus()) ? ApprovalDecisionType.APPROVED
                : TaskStatus.REJECTED.name().equals(task.getStatus()) ? ApprovalDecisionType.REJECTED
                : TaskStatus.EXPIRED.name().equals(task.getStatus()) ? ApprovalDecisionType.EXPIRED : null;
        if (decisionType == null) throw new AgentException("任务尚未形成可恢复决策，当前状态: " + task.getStatus());
        return ResumeRunRequest.builder().runId(sessionId).approvalTaskId(String.valueOf(approvalTaskId))
                .decisionType(decisionType).operatorId(session.getDoctorId())
                .requestedAt(System.currentTimeMillis()).build();
    }
}
