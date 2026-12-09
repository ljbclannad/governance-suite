package com.health.agent.service.agent;

import com.health.agent.learning.model.AgentOutcomeAttribution;
import com.health.agent.learning.model.AgentRunOutcome;
import com.health.agent.learning.model.AgentRunStrategySnapshot;
import com.health.agent.learning.service.AgentOutcomeAttributionService;
import com.health.agent.learning.service.AgentOutcomeRecorder;
import com.health.agent.learning.service.AgentRunStrategySnapshotRecorder;
import com.lx.governance.agentplatform.model.RunReplayView;
import com.lx.governance.agentplatform.runtime.RunReplayService;
import org.springframework.stereotype.Service;

import java.util.Map;

import static com.health.agent.service.agent.PlatformMappingSupport.linkedMap;

@Service
public class DoctorRunReplayService {
    private final RunReplayService runReplayService;
    private final AgentRunStrategySnapshotRecorder strategySnapshotRecorder;
    private final AgentOutcomeRecorder outcomeRecorder;
    private final AgentOutcomeAttributionService attributionService;

    public DoctorRunReplayService(
            RunReplayService runReplayService, AgentRunStrategySnapshotRecorder strategySnapshotRecorder,
            AgentOutcomeRecorder outcomeRecorder, AgentOutcomeAttributionService attributionService) {
        this.runReplayService = runReplayService;
        this.strategySnapshotRecorder = strategySnapshotRecorder;
        this.outcomeRecorder = outcomeRecorder;
        this.attributionService = attributionService;
    }

    public RunReplayView getReplayByRunId(String runId) {
        RunReplayView view = runReplayService.replayByRunId(runId)
                .orElseThrow(() -> new IllegalArgumentException("未找到对应 run: " + runId));
        return view.toBuilder()
                .strategySnapshot(strategySnapshotRecorder.findByRunId(runId).map(this::snapshotToMap).orElse(null))
                .outcome(outcomeRecorder.findByRunId(runId).map(this::outcomeToMap).orElse(null))
                .attribution(attributionService.findByRunId(runId).map(this::attributionToMap).orElse(null))
                .build();
    }

    private Map<String, Object> snapshotToMap(AgentRunStrategySnapshot s) {
        return linkedMap("runId", s.getRunId(), "sessionId", s.getSessionId(), "scene", s.getScene(),
                "taskType", s.getTaskType(), "promptVersion", s.getPromptVersion(), "selectorVersion", s.getSelectorVersion(),
                "selectedAgentIds", s.getSelectedAgentIds(), "selectionMode", s.getSelectionMode(),
                "toolCatalogVersion", s.getToolCatalogVersion(), "toolSequence", s.getToolSequence(),
                "memoryProfile", s.getMemoryProfile(), "memoryRetrievalCount", s.getMemoryRetrievalCount(),
                "memoryRerankApplied", s.getMemoryRerankApplied(), "degradationLevel", s.getDegradationLevel(),
                "parallelEnabled", s.getParallelEnabled(), "fallbackAllowed", s.getFallbackAllowed(),
                "timeoutMillis", s.getTimeoutMillis(), "patientVisibleOnly", s.getPatientVisibleOnly());
    }

    private Map<String, Object> outcomeToMap(AgentRunOutcome o) {
        return linkedMap("runId", o.getRunId(), "sessionId", o.getSessionId(), "scene", o.getScene(),
                "taskType", o.getTaskType(), "customerId", o.getCustomerId(), "doctorId", o.getDoctorId(),
                "finalStatus", o.getFinalStatus(), "outcomeLabel", o.getOutcomeLabel() != null ? o.getOutcomeLabel().name() : null,
                "fallbackUsed", o.getFallbackUsed(), "manualReviewRequired", o.getManualReviewRequired(),
                "manualOverride", o.getManualOverride(), "doctorAccepted", o.getDoctorAccepted(),
                "doctorRejected", o.getDoctorRejected(), "evidenceSufficient", o.getEvidenceSufficient(),
                "toolErrorCount", o.getToolErrorCount(), "retryCount", o.getRetryCount(),
                "durationMs", o.getDurationMs(), "errorCode", o.getErrorCode(), "errorMessage", o.getErrorMessage());
    }

    private Map<String, Object> attributionToMap(AgentOutcomeAttribution a) {
        return linkedMap("runId", a.getRunId(), "sessionId", a.getSessionId(), "scene", a.getScene(),
                "taskType", a.getTaskType(), "primaryCause", a.getPrimaryCause() != null ? a.getPrimaryCause().name() : null,
                "secondaryCauses", a.getSecondaryCauses(), "confidence", a.getConfidence(), "evidenceSummary", a.getEvidenceSummary());
    }
}
