package com.health.agent.dto.patient;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentTaskConstraints {
    private Boolean patientVisibleResponseOnly, requireHumanReviewForHighRisk,
            requireEvidence, requireAuditTrail, fallbackToDirectChatOnFailure;
    private Integer timeoutMillis;
    private String idempotencyKey;
}
