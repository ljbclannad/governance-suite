package com.health.agent.dto.patient;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoctorAssistantPendingTaskPayload {
    private Long pendingTaskId, expireAt;
    private String agentSessionId, toolName, toolDescription, reason, status, reviewComment;
}
