package com.health.agent.dto.patient;

import com.health.agent.dto.agent.AgentExecutionCommand;
import com.lx.governance.agentplatform.model.PlatformContext;
import com.lx.governance.agentplatform.model.PlatformTraceContext;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoctorAssistantTaskRequest {
    @NotNull(message = "taskType 不能为空")
    private TaskType taskType;
    @Size(max = 500, message = "goal 长度不能超过 500")
    private String goal;
    @NotBlank(message = "customerId 不能为空")
    private String customerId;
    private String doctorId;
    private AgentTaskSource source;
    @NotBlank(message = "patientMessage 不能为空")
    @Size(max = 2000, message = "patientMessage 长度不能超过 2000")
    private String patientMessage;
    @NotBlank(message = "conversationId 不能为空")
    private String conversationId;
    @NotBlank(message = "correlationId 不能为空")
    private String correlationId;
    private PlatformTraceContext traceContext;
    private PlatformContext platformContext;
    private Map<String, Object> sessionContext, profileSnapshot, triggerDecision;
    private MemorySnapshot memorySnapshot;
    private AgentTaskConstraints constraints;

    public AgentExecutionCommand toExecutionCommand() {
        return AgentExecutionCommand.builder()
                .goal(goal).customerId(customerId).doctorId(doctorId)
                .conversationId(conversationId).correlationId(correlationId)
                .traceContext(traceContext).platformContext(platformContext)
                .source(source).taskType(taskType).patientMessage(patientMessage)
                .sessionContext(sessionContext).profileSnapshot(profileSnapshot)
                .memorySnapshot(memorySnapshot).triggerDecision(triggerDecision)
                .constraints(constraints).build();
    }
}
