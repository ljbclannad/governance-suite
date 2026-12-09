package com.lx.governance.aichat.dto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RequiredField {
    private String path;
    private String name;
    private DiagnosisResult.FieldPriority priority;
    private String question;
}
