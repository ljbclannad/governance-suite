package com.lx.governance.aichat.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.lx.governance.aichat.evaluation.EvaluationBinding;
import com.lx.governance.aichat.evaluation.EvaluationCaptureContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

@Data
public class ChatRequest {
    @NotBlank(message = "Group ID cannot be blank") private String groupId;
    @NotBlank(message = "Message cannot be blank") private String message;
    private String customerId, userId, tenantId, conversationId, requestId;
    @JsonIgnore private boolean verifiedPatient;
    private Long messageTimestamp;
    @Valid private EvaluationBinding evaluation;
    @JsonIgnore @ToString.Exclude @EqualsAndHashCode.Exclude
    private EvaluationCaptureContext evaluationCaptureContext;
}
