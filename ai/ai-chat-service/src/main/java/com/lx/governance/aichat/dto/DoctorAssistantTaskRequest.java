package com.lx.governance.aichat.dto;

import com.lx.governance.agentplatform.model.PlatformContext;
import com.lx.governance.agentplatform.model.PlatformTraceContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class DoctorAssistantTaskRequest {
    private TaskType taskType;
    private AgentTaskSource source;
    private String goal, customerId, doctorId, patientMessage, conversationId, correlationId;
    private PlatformTraceContext traceContext;
    private PlatformContext platformContext;
    private SessionContext sessionContext;
    private UserProfileDTO profileSnapshot;
    private LayeredMemories memorySnapshot;
    private TaskTriggerDecision triggerDecision;
    private AgentTaskConstraints constraints;
}
