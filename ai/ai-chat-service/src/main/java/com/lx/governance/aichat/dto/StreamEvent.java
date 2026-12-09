package com.lx.governance.aichat.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class StreamEvent {
    private EventType type;
    private String content, stage, status, conversationId, error;
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private PatientFollowUpStatus followUp;
    private Map<String, Object> details;
    @JsonIgnore @ToString.Exclude
    private DoctorAssistantTaskResponse evaluationTaskResponse;
    private Integer errorCode;
    private TokenUsage tokenUsage;
    private Long timestamp;

    public enum EventType { START, CONTENT, STATUS, DONE, ERROR }
    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class TokenUsage { private Integer promptTokens, completionTokens, totalTokens; }

    public static StreamEvent start(String conversationId) {
        return builder().type(EventType.START).conversationId(conversationId).timestamp(System.currentTimeMillis()).build();
    }
    public static StreamEvent content(String content) {
        return builder().type(EventType.CONTENT).content(content).timestamp(System.currentTimeMillis()).build();
    }
    public static StreamEvent done(String conversationId, TokenUsage tokenUsage) {
        return builder().type(EventType.DONE).conversationId(conversationId).tokenUsage(tokenUsage).timestamp(System.currentTimeMillis()).build();
    }
    public static StreamEvent status(String stage, String status, Map<String, Object> details) {
        return builder().type(EventType.STATUS).stage(stage).status(status).details(details).timestamp(System.currentTimeMillis()).build();
    }
    public static StreamEvent error(String error, Integer errorCode) {
        return builder().type(EventType.ERROR).error(error).errorCode(errorCode).timestamp(System.currentTimeMillis()).build();
    }
}
