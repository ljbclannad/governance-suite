package com.health.agent.dto.agent;

import com.health.agent.dto.patient.AgentTaskConstraints;
import com.health.agent.dto.patient.AgentTaskSource;
import com.health.agent.dto.patient.MemorySnapshot;
import com.health.agent.dto.patient.TaskType;
import com.lx.governance.agentplatform.model.PlatformContext;
import com.lx.governance.agentplatform.model.PlatformTraceContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentExecutionCommand {
    private String goal, customerId, doctorId, conversationId, correlationId, patientMessage;
    private PlatformTraceContext traceContext;
    private PlatformContext platformContext;
    private AgentTaskSource source;
    private TaskType taskType;
    private Map<String, Object> sessionContext, profileSnapshot, triggerDecision;
    private MemorySnapshot memorySnapshot;
    private AgentTaskConstraints constraints;
}
