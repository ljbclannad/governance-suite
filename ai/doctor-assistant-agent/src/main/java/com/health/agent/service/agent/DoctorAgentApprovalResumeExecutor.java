package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.health.agent.exception.AgentException;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.AgentContext;
import com.health.agent.model.AgentSession;
import com.health.agent.model.Message;
import com.health.agent.model.PendingTask;
import com.health.agent.model.SessionStatus;
import com.health.agent.model.Step;
import com.health.agent.model.TaskStatus;
import com.lx.governance.agentplatform.runtime.ApprovalResumeExecutor;
import org.springframework.stereotype.Component;

@Component
public class DoctorAgentApprovalResumeExecutor implements ApprovalResumeExecutor<AgentApprovalResumeState> {
    private final DoctorPlatformResumeStateService platformResumeStateService;
    private final AgentSessionService sessionService;
    private final PendingTaskService pendingTaskService;

    public DoctorAgentApprovalResumeExecutor(
            DoctorPlatformResumeStateService platformResumeStateService,
            AgentSessionService sessionService, PendingTaskService pendingTaskService) {
        this.platformResumeStateService = platformResumeStateService;
        this.sessionService = sessionService;
        this.pendingTaskService = pendingTaskService;
    }

    @Override
    public AgentApprovalResumeState loadApprovedResumeState(String sessionId, String approvalTaskId) {
        var platformState = platformResumeStateService.loadResumeState(sessionId, approvalTaskId).orElse(null);
        AgentSession session = platformState != null ? platformState.getSession() : sessionService.getById(sessionId);
        if (session == null) throw new AgentException("会话不存在: " + sessionId);
        if (!SessionStatus.PAUSED.name().equals(session.getStatus())) {
            throw new AgentException("会话状态不正确，当前状态: " + session.getStatus());
        }
        PendingTask task = pendingTaskService.findById(approvalTaskId);
        if (task == null && platformState != null) task = platformState.getPendingTask();
        if (task == null) throw new AgentException("任务不存在: " + approvalTaskId);
        if (!sessionId.equals(task.getAgentSessionId())) throw new AgentException("任务不属于该会话");
        if (!TaskStatus.APPROVED.name().equals(task.getStatus())) {
            throw new AgentException("任务未批准，当前状态: " + task.getStatus());
        }
        AgentContext context = platformState != null ? platformState.getContext() : parseContext(session);
        return AgentApprovalResumeState.builder()
                .session(session).pendingTask(task)
                .history(platformState != null ? platformState.getHistory() : JSON.parseArray(session.getHistoryJson(), Step.class))
                .messages(platformState != null ? platformState.getMessages() : JSON.parseArray(session.getMessagesJson(), Message.class))
                .context(context)
                .currentStep(platformState != null ? platformState.getCurrentStep() : session.getCurrentStep() != null ? session.getCurrentStep() : 0)
                .approvedAction(JSON.parseObject(task.getInputJson(), ActionDecision.class))
                .build();
    }

    private AgentContext parseContext(AgentSession s) {
        String json = s.getContextJson();
        AgentContext parsed = json == null || json.isBlank() ? null : JSON.parseObject(json, AgentContext.class);
        return parsed != null ? parsed : AgentContext.initialize(s.getCustomerId(), s.getDoctorId(), s.getGoal());
    }
}
