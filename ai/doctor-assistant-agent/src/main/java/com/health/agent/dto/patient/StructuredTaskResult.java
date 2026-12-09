package com.health.agent.dto.patient;

import com.health.agent.model.StructuredEvidenceItem;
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
public class StructuredTaskResult {
    private String summary, riskLevel;
    private Boolean needsAttention;
    @Builder.Default
    private List<String> keyFindings = new ArrayList<>();
    @Builder.Default
    private List<String> recommendedActions = new ArrayList<>();
    @Builder.Default
    private List<String> uncertainties = new ArrayList<>();
    @Builder.Default
    private List<String> supportingEvidence = new ArrayList<>();
    @Builder.Default
    private List<String> evidenceSources = new ArrayList<>();
    @Builder.Default
    private List<String> inferences = new ArrayList<>();
    @Builder.Default
    private List<StructuredEvidenceItem> evidenceDetails = new ArrayList<>();
}
