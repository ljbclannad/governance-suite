package com.lx.governance.aichat.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ChatResponse {
    private Boolean success;
    private String message, conversationId, errorMessage;
    private Long timestamp;
    private List<SimilarConversation> recommendations;
    private List<PatientVisibleEvidence> patientVisibleEvidence;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private PatientFollowUpStatus followUp;

    public static ChatResponse success(String message, String conversationId) { return success(message, conversationId, null); }
    public static ChatResponse success(String message, String conversationId, List<PatientVisibleEvidence> evidence) {
        return builder().success(true).message(message).conversationId(conversationId)
                .patientVisibleEvidence(evidence).timestamp(System.currentTimeMillis()).build();
    }
    public static ChatResponse successWithRecommendations(String message, String conversationId, List<SimilarConversation> recs) {
        return builder().success(true).message(message).conversationId(conversationId)
                .recommendations(recs).timestamp(System.currentTimeMillis()).build();
    }
    public static ChatResponse error(String errorMessage) {
        return builder().success(false).errorMessage(errorMessage).timestamp(System.currentTimeMillis()).build();
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class SimilarConversation {
        private String id, userMessage, aiResponse;
        private LocalDateTime createTime;
        private Double score;
    }
}
