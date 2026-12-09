package com.health.agent.learning.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRunStrategySnapshot {
    private String runId, sessionId, scene, taskType, promptVersion, selectorVersion, selectionMode,
            toolCatalogVersion, degradationLevel;
    private List<String> selectedAgentIds, toolSequence;
    private Map<String, Object> memoryProfile;
    private Integer memoryRetrievalCount, timeoutMillis;
    private Boolean memoryRerankApplied, parallelEnabled, fallbackAllowed, patientVisibleOnly;
}
