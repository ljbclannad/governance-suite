package com.health.agent.service.agent;

import com.health.agent.config.DoctorAgentPlatformProperties;
import com.health.agent.engine.ReActPromptBuilder;
import com.health.agent.model.AgentSession;
import com.health.agent.model.PendingTask;
import com.lx.governance.agentplatform.model.*;
import com.lx.governance.agentplatform.runtime.*;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.health.agent.service.agent.PlatformMappingSupport.*;

@Service
public class DoctorPlatformRunPersistenceService {
    private final AgentSessionPlatformSnapshotMapper snapshotMapper;
    private final RunPersistenceRepository runPersistenceRepository;
    private final ConversationRunLinkRepository conversationRunLinkRepository;
    private final PlatformAuditEventRepository platformAuditEventRepository;
    private final PlatformMetricsService platformMetricsService;
    private final PromptRegistry promptRegistry;
    private final DoctorAgentPlatformProperties platformProperties;

    public DoctorPlatformRunPersistenceService(
            AgentSessionPlatformSnapshotMapper snapshotMapper, RunPersistenceRepository runPersistenceRepository,
            ConversationRunLinkRepository conversationRunLinkRepository, PlatformAuditEventRepository platformAuditEventRepository,
            PlatformMetricsService platformMetricsService, PromptRegistry promptRegistry,
            DoctorAgentPlatformProperties platformProperties) {
        this.snapshotMapper = snapshotMapper;
        this.runPersistenceRepository = runPersistenceRepository;
        this.conversationRunLinkRepository = conversationRunLinkRepository;
        this.platformAuditEventRepository = platformAuditEventRepository;
        this.platformMetricsService = platformMetricsService;
        this.promptRegistry = promptRegistry;
        this.platformProperties = platformProperties;
    }

    public RunPersistenceSnapshot persistPatientTaskRun(
            AgentSession session, List<PendingTask> pendingTasks, String conversationId,
            PlatformOutcomeMode outcomeMode, String triggerSource, String fallbackReason) {
        if (session == null) return null;
        RunPersistenceSnapshot snapshot = snapshotMapper.toSnapshot(session, pendingTasks, workflowId(), agentId());
        runPersistenceRepository.save(snapshot);
        if (conversationId != null && !conversationId.isBlank()) {
            LocalDateTime linked = session.getUpdatedAt() != null ? session.getUpdatedAt() : session.getCreatedAt();
            conversationRunLinkRepository.save(ConversationRunLink.builder()
                    .conversationId(conversationId).sessionId(session.getId()).runId(session.getId())
                    .runType(snapshot.getRun().getRunType()).entryMode(PlatformEntryMode.AGENT_RUN)
                    .outcomeMode(outcomeMode).triggerSource(triggerSource).fallbackReason(fallbackReason)
                    .linkedAt(linked != null ? toEpochMillis(linked) : System.currentTimeMillis()).build());
        }
        publishAudit(snapshot.getRun().getRunId(), conversationId, PlatformAuditEventType.RUN_PERSISTED,
                payloadOf("outcomeMode", outcomeMode != null ? outcomeMode.name() : null,
                        "triggerSource", triggerSource, "fallbackReason", fallbackReason));
        if (platformMetricsService != null && snapshot.getRun() != null) {
            boolean reqApproval = pendingTasks != null && pendingTasks.stream().anyMatch(t -> t != null && t.getId() != null);
            boolean degraded = fallbackReason != null && !fallbackReason.isBlank();
            platformMetricsService.recordRunLifecycle(snapshot.getRun().getAgentId(), snapshot.getRun().getRunType(),
                    snapshot.getRun().getStatus(), degraded, reqApproval, fallbackReason, resolveDurationMs(session));
        }
        return snapshot;
    }

    public void syncApprovalStatus(PendingTask pendingTask) {
        if (pendingTask == null || pendingTask.getAgentSessionId() == null || pendingTask.getId() == null) return;
        RunPersistenceSnapshot snapshot = runPersistenceRepository.findSnapshotByRunId(pendingTask.getAgentSessionId()).orElse(null);
        if (snapshot == null || snapshot.getRun() == null) return;
        List<ApprovalTask> updated = new ArrayList<>();
        boolean replaced = false;
        if (snapshot.getApprovalTasks() != null) {
            for (ApprovalTask t : snapshot.getApprovalTasks()) {
                if (t != null && String.valueOf(pendingTask.getId()).equals(t.getApprovalTaskId())) {
                    updated.add(t.toBuilder().status(toApprovalStatus(pendingTask.getStatus())).build());
                    replaced = true;
                } else updated.add(t);
            }
        }
        if (!replaced) updated.add(toApprovalTask(pendingTask));
        var builder = snapshot.toBuilder();
        builder.clearApprovalTasks();
        updated.forEach(builder::approvalTask);
        runPersistenceRepository.save(builder.build());
        publishAudit(pendingTask.getAgentSessionId(), snapshot.getRun().getConversationId(),
                PlatformAuditEventType.APPROVAL_STATUS_SYNCED,
                payloadOf("approvalTaskId", String.valueOf(pendingTask.getId()),
                        "approvalStatus", pendingTask.getStatus(), "reviewComment", pendingTask.getReviewComment()));
    }

    private void publishAudit(String runId, String convId, PlatformAuditEventType type, Map<String, Object> payload) {
        if (platformAuditEventRepository == null || runId == null) return;
        String promptVer = promptRegistry == null ? ReActPromptBuilder.DEFAULT_PROMPT_VERSION
                : promptRegistry.findActiveVersion(ReActPromptBuilder.DOCTOR_SCENE, ReActPromptBuilder.DOCTOR_AGENT,
                PromptTemplateType.SYSTEM).orElse(ReActPromptBuilder.DEFAULT_PROMPT_VERSION);
        String toolVer = platformProperties != null && platformProperties.getToolVersion() != null
                ? platformProperties.getToolVersion() : "doctor-toolkit-v1";
        platformAuditEventRepository.save(PlatformAuditEvent.builder()
                .auditEventId(runId + ":" + type.name() + ":" + System.currentTimeMillis())
                .eventType(type).runId(runId).conversationId(convId).agentId(agentId())
                .promptVersion(promptVer).toolVersion(toolVer)
                .outputScope(PlatformAuditOutputScope.INTERNAL_ONLY).payload(payload).createdAt(System.currentTimeMillis()).build());
    }

    private long resolveDurationMs(AgentSession s) {
        if (s == null || s.getCreatedAt() == null) return 0L;
        LocalDateTime end = s.getCompletedAt() != null ? s.getCompletedAt() : s.getUpdatedAt() != null ? s.getUpdatedAt() : s.getCreatedAt();
        return Duration.between(s.getCreatedAt(), end).toMillis();
    }

    private String workflowId() { return platformProperties != null && platformProperties.getWorkflowId() != null ? platformProperties.getWorkflowId() : "doctor-patient-task-v1"; }
    private String agentId() { return platformProperties != null && platformProperties.getPlatformAgentId() != null ? platformProperties.getPlatformAgentId() : "doctor-assistant-agent"; }
}
