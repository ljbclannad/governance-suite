package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.health.agent.model.AgentContext;
import com.health.agent.model.AgentSession;
import com.health.agent.model.Message;
import com.health.agent.model.PendingTask;
import com.health.agent.model.SessionStatus;
import com.health.agent.model.Step;
import com.lx.governance.agentplatform.model.ApprovalTask;
import com.lx.governance.agentplatform.model.Run;
import com.lx.governance.agentplatform.model.RunPersistenceSnapshot;
import com.lx.governance.agentplatform.model.RunStatus;
import com.lx.governance.agentplatform.runtime.RunPersistenceRepository;
import lombok.Builder;
import lombok.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class DoctorPlatformResumeStateService {
    private final RunPersistenceRepository runPersistenceRepository;

    public DoctorPlatformResumeStateService(RunPersistenceRepository runPersistenceRepository) {
        this.runPersistenceRepository = runPersistenceRepository;
    }

    public Optional<PlatformResumeState> loadResumeState(String sessionId, String approvalTaskId) {
        if (sessionId == null || sessionId.isBlank()) return Optional.empty();
        RunPersistenceSnapshot snapshot = runPersistenceRepository.findSnapshotByRunId(sessionId).orElse(null);
        if (snapshot == null || snapshot.getRun() == null || snapshot.getRun().getStatus() != RunStatus.WAITING_APPROVAL) {
            return Optional.empty();
        }
        Run run = snapshot.getRun();
        ApprovalTask approvalTask = snapshot.getApprovalTasks() == null ? null : snapshot.getApprovalTasks().stream()
                .filter(t -> t != null && approvalTaskId != null && approvalTaskId.equals(t.getApprovalTaskId()))
                .findFirst().orElse(null);
        return Optional.of(PlatformResumeState.builder()
                .session(toSession(run))
                .pendingTask(toPendingTask(approvalTask))
                .history(JSON.parseArray(str(run.getInput(), "historyJson"), Step.class))
                .messages(JSON.parseArray(str(run.getInput(), "messagesJson"), Message.class))
                .context(parseContext(run))
                .currentStep(readCurrentStep(run))
                .build());
    }

    private AgentSession toSession(Run run) {
        return AgentSession.builder()
                .id(run.getRunId()).customerId(str(run.getInput(), "customerId"))
                .doctorId(str(run.getInput(), "doctorId")).goal(str(run.getInput(), "goal"))
                .status(SessionStatus.PAUSED.name()).historyJson(str(run.getInput(), "historyJson"))
                .messagesJson(str(run.getInput(), "messagesJson")).contextJson(str(run.getInput(), "contextJson"))
                .currentStep(readCurrentStep(run)).finalAnswer(str(run.getOutput(), "finalAnswer"))
                .errorMessage(str(run.getOutput(), "errorMessage")).build();
    }

    private PendingTask toPendingTask(ApprovalTask t) {
        if (t == null) return null;
        return PendingTask.builder().id(parseLong(t.getApprovalTaskId())).agentSessionId(t.getRunId())
                .doctorId(t.getAssigneeId()).toolName(t.getTaskKey()).toolDescription(t.getTaskName())
                .reason(t.getReason()).status(t.getStatus() != null ? t.getStatus().name() : null).build();
    }

    private AgentContext parseContext(Run run) {
        String json = str(run.getInput(), "contextJson");
        AgentContext parsed = json == null || json.isBlank() ? null : JSON.parseObject(json, AgentContext.class);
        return parsed != null ? parsed : AgentContext.initialize(
                str(run.getInput(), "customerId"), str(run.getInput(), "doctorId"), str(run.getInput(), "goal"));
    }

    private int readCurrentStep(Run run) {
        Object val = run.getInput() != null ? run.getInput().get("currentStep") : null;
        if (val instanceof Number n) return n.intValue();
        if (val instanceof String s && !s.isBlank()) {
            try { return Integer.parseInt(s); } catch (NumberFormatException ignore) { return 0; }
        }
        return 0;
    }

    private String str(Map<String, Object> map, String key) {
        Object val = map != null && key != null ? map.get(key) : null;
        return val != null ? String.valueOf(val) : null;
    }

    private Long parseLong(String value) {
        if (value == null || value.isBlank()) return null;
        try { return Long.parseLong(value); } catch (NumberFormatException ignore) { return null; }
    }

    @Builder
    @Value
    public static class PlatformResumeState {
        AgentSession session;
        PendingTask pendingTask;
        List<Step> history;
        List<Message> messages;
        AgentContext context;
        int currentStep;
    }
}
