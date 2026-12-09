package com.health.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StructuredEvidenceItem {
    private String summary, source, evidenceType, title, snippet, trustLevel, hitReason;
    private Boolean upstream;
    private Double score;
}
