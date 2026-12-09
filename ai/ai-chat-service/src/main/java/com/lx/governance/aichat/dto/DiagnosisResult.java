package com.lx.governance.aichat.dto;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class DiagnosisResult {
    private boolean needsCompletion;
    private List<MissingField> missingFields;
    private String reason, intent;
    private double confidence;

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class MissingField {
        private String fieldPath, fieldName, suggestedQuestion;
        private FieldPriority priority;
    }

    public enum FieldPriority { HIGH, MEDIUM, LOW }
}
