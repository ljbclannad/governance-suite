package com.health.agent.vector;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.List;

@Data
public class CaseVector {
    private String caseId, customerId, description, diagnosis;
    private List<String> symptoms, chronicDiseases, medications;
    private List<Float> embedding;
    private LocalDateTime createdAt;
    private Float similarity;
}
