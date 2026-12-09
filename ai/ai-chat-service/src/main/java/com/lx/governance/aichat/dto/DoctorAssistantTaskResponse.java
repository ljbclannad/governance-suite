package com.lx.governance.aichat.dto;

import com.lx.governance.agentplatform.model.PlatformTraceContext;
import com.lx.governance.agentplatform.model.WorkbenchPayload;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class DoctorAssistantTaskResponse {
    private String agentSessionId, taskId, conversationId, correlationId, patientSafeReply;
    private DoctorAssistantTaskStatus status;
    private TaskType taskType;
    private List<PatientVisibleEvidence> patientVisibleEvidence;
    private StructuredTaskResult structuredResult;
    private Map<String, Object> doctorWorkbenchPayload;
    private WorkbenchPayload platformWorkbenchPayload;
    private PlatformTraceContext traceContext;
    private String executionPath, agentExecutionStatus, fallbackReason, errorMessage;
    private Boolean needsHumanReview;
    private DoctorAssistantPendingTaskPayload pendingTask;
}
