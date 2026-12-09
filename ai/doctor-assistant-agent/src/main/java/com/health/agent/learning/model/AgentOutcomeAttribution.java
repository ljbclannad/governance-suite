package com.health.agent.learning.model;

import com.health.agent.learning.enums.AgentPrimaryCause;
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
public class AgentOutcomeAttribution {
    private String runId, sessionId, scene, taskType;
    private AgentPrimaryCause primaryCause;
    private List<String> secondaryCauses;
    private Double confidence;
    private Map<String, Object> evidenceSummary;
}
