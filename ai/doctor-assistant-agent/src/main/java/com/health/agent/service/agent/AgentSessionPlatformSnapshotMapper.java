package com.health.agent.service.agent;

import com.health.agent.model.AgentSession;
import com.health.agent.model.PendingTask;
import com.health.agent.model.SessionStatus;
import com.health.agent.model.TaskStatus;
import com.lx.governance.agentplatform.model.*;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.*;

import static com.health.agent.service.agent.PlatformMappingSupport.*;

@Component
public class AgentSessionPlatformSnapshotMapper {
    public RunPersistenceSnapshot toSnapshot(AgentSession s, List<PendingTask> pendingTasks, String workflowId, String agentId) {
        Objects.requireNonNull(s, "session must not be null");
        List<PendingTask> tasks = pendingTasks != null ? pendingTasks : List.of();
        RunStatus status = toRunStatus(s.getStatus(), tasks);
        Long createdAt = toEpochMillis(s.getCreatedAt());
        Long endedAt = (status == RunStatus.COMPLETED || status == RunStatus.FAILED)
                ? (toEpochMillis(s.getCompletedAt()) != null ? toEpochMillis(s.getCompletedAt()) : toEpochMillis(s.getUpdatedAt()))
                : null;
        Map<String, Object> output = linkedMap("finalAnswer", s.getFinalAnswer(), "errorMessage", s.getErrorMessage());
        Map<String, Object> input = linkedMap("customerId", s.getCustomerId(), "doctorId", s.getDoctorId(),
                "goal", s.getGoal(), "historyJson", s.getHistoryJson(), "messagesJson", s.getMessagesJson(),
                "contextJson", s.getContextJson(), "currentStep", s.getCurrentStep());
        Run.RunBuilder run = Run.builder().runId(s.getId()).sessionId(s.getId()).workflowId(workflowId)
                .agentId(agentId).runType(RunType.TASK).status(status).input(input).output(output)
                .createdAt(createdAt).startedAt(createdAt).endedAt(endedAt);
        if (s.getCurrentStep() != null) {
            run.step(RunStep.builder().stepIndex(s.getCurrentStep()).stepId(s.getId() + ":step:" + s.getCurrentStep())
                    .nodeType("react_loop").nodeName("doctor-session-loop").agentId(agentId).status(status)
                    .input(Map.of("goal", s.getGoal() != null ? s.getGoal() : "")).output(output)
                    .errorMessage(s.getErrorMessage()).startedAt(createdAt).endedAt(endedAt).build());
        }
        buildEvents(s, tasks, status, createdAt).forEach(run::event);
        var builder = RunPersistenceSnapshot.builder().run(run.build())
                .legacyRunTable("agent_session").legacyRunId(s.getId()).legacyApprovalTable("agent_pending_task");
        for (PendingTask pt : tasks) {
            builder.approvalTask(toApprovalTask(pt));
            if (pt.getId() != null) builder.legacyApprovalId(String.valueOf(pt.getId()));
        }
        return builder.build();
    }

    private List<RunEvent> buildEvents(AgentSession s, List<PendingTask> tasks, RunStatus status, Long createdAt) {
        List<RunEvent> events = new ArrayList<>();
        Long updatedAt = toEpochMillis(s.getUpdatedAt()), completedAt = toEpochMillis(s.getCompletedAt());
        if (createdAt != null) {
            events.add(event(s.getId(), RunEventType.RUN_CREATED, "legacy session created", createdAt,
                    payloadOf("customerId", s.getCustomerId(), "doctorId", s.getDoctorId(), "goal", s.getGoal())));
            events.add(event(s.getId(), RunEventType.RUN_STARTED, "legacy session started", createdAt,
                    payloadOf("currentStep", s.getCurrentStep())));
        }
        if (status == RunStatus.WAITING_APPROVAL) {
            Long suspendedAt = tasks.stream().map(PendingTask::getCreatedAt).filter(Objects::nonNull)
                    .min(LocalDateTime::compareTo).map(PlatformMappingSupport::toEpochMillis)
                    .orElse(updatedAt != null ? updatedAt : createdAt);
            List<Map<String, Object>> pending = tasks.stream().filter(Objects::nonNull)
                    .map(t -> linkedMap("taskId", t.getId(), "toolName", t.getToolName(),
                            "toolDescription", t.getToolDescription(), "reason", t.getReason(), "status", t.getStatus()))
                    .toList();
            events.add(event(s.getId(), RunEventType.WAITING_APPROVAL, "waiting approval", suspendedAt, payloadOf("pendingTasks", pending)));
        }
        if (status == RunStatus.COMPLETED) {
            events.add(event(s.getId(), RunEventType.RUN_COMPLETED, "legacy session completed",
                    completedAt != null ? completedAt : updatedAt, payloadOf("finalAnswer", s.getFinalAnswer())));
        } else if (status == RunStatus.FAILED) {
            events.add(event(s.getId(), RunEventType.RUN_FAILED, "legacy session failed",
                    completedAt != null ? completedAt : updatedAt, payloadOf("errorMessage", s.getErrorMessage())));
        }
        return events;
    }

    private RunEvent event(String runId, RunEventType type, String msg, Long ts, Map<String, Object> payload) {
        return RunEvent.builder().eventId(runId + ":" + type.name() + ":" + (ts != null ? ts : 0L))
                .runId(runId).eventType(type).message(msg).payload(payload).createdAt(ts).build();
    }

    private RunStatus toRunStatus(String status, List<PendingTask> tasks) {
        if (tasks.stream().anyMatch(t -> t != null && TaskStatus.PENDING.name().equalsIgnoreCase(t.getStatus()))) return RunStatus.WAITING_APPROVAL;
        if (status == null || status.isBlank()) return RunStatus.PENDING;
        try {
            return switch (SessionStatus.valueOf(status)) {
                case RUNNING -> RunStatus.RUNNING;
                case PAUSED -> RunStatus.WAITING_APPROVAL;
                case COMPLETED -> RunStatus.COMPLETED;
                case FAILED -> RunStatus.FAILED;
            };
        } catch (IllegalArgumentException ignore) { return RunStatus.PENDING; }
    }
}
