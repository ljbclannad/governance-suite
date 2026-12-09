package com.health.agent.dto.patient;

import com.lx.governance.agentplatform.model.PlatformTraceContext;
import com.lx.governance.agentplatform.model.WorkbenchPayload;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DoctorAssistantTaskResponse {
    private String agentSessionId, taskId, conversationId, correlationId, patientSafeReply,
            executionPath, agentExecutionStatus, fallbackReason, errorMessage;
    private DoctorAssistantTaskStatus status;
    private TaskType taskType;
    private List<PatientVisibleEvidence> patientVisibleEvidence;
    private StructuredTaskResult structuredResult;
    private DoctorWorkbenchPayload doctorWorkbenchPayload;
    private WorkbenchPayload platformWorkbenchPayload;
    private PlatformTraceContext traceContext;
    private Boolean needsHumanReview;
    private DoctorAssistantPendingTaskPayload pendingTask;
}
