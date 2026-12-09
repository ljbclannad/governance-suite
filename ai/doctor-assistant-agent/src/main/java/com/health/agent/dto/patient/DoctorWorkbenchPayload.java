package com.health.agent.dto.patient;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoctorWorkbenchPayload {
    private String agentSessionId, taskId, conversationId, correlationId, source, auditTag, reviewStatus,
            executionPath, agentExecutionStatus, fallbackReason, taskType, riskLevel, evidenceChainSummary;
    private Boolean needsAttention, needsHumanReview;
    @Builder.Default
    private List<String> keyFindings = new ArrayList<>();
    @Builder.Default
    private List<String> recommendedActions = new ArrayList<>();
    @Builder.Default
    private List<String> evidenceSources = new ArrayList<>();
    @Builder.Default
    private List<String> upstreamEvidenceSources = new ArrayList<>();
    @Builder.Default
    private List<String> agentEvidenceSources = new ArrayList<>();
    @Builder.Default
    private List<String> inferenceEvidence = new ArrayList<>();
    @Builder.Default
    private List<String> uncertainties = new ArrayList<>();
    @Builder.Default
    private List<EvidenceDetail> evidenceDetails = new ArrayList<>();
    @Builder.Default
    private List<PatientVisibleEvidence> patientVisibleEvidence = new ArrayList<>();
    private DoctorAssistantPendingTaskPayload pendingTask;
}
