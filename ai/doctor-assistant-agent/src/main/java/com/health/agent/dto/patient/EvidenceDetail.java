package com.health.agent.dto.patient;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvidenceDetail {
    private String summary, source, evidenceType, title, snippet, trustLevel, hitReason;
    private Boolean upstream;
    private Double score;
}
