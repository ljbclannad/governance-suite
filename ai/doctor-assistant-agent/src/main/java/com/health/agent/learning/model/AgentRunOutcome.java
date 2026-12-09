package com.health.agent.learning.model;

import com.health.agent.learning.enums.AgentOutcomeLabel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentRunOutcome {
    private String runId, sessionId, scene, taskType, customerId, doctorId, finalStatus, errorCode, errorMessage;
    private AgentOutcomeLabel outcomeLabel;
    private Boolean fallbackUsed, manualReviewRequired, manualOverride, doctorAccepted, doctorRejected, evidenceSufficient;
    private Integer toolErrorCount, retryCount;
    private Long durationMs;
}
