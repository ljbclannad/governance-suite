package com.lx.governance.aichat.dto;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskTriggerContext {
    private String customerId;
    private String userId;
    private String groupId;
    private String tenantId;
    private String conversationId;
    private String message;
    private SessionContext sessionContext;
}
