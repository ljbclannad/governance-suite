package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.model.PlatformContext;
import com.lx.governance.agentplatform.model.PlatformContextBudget;
import com.lx.governance.agentplatform.model.PlatformContextChannel;
import com.lx.governance.agentplatform.model.PlatformContextDomain;
import com.lx.governance.agentplatform.model.PlatformContextField;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import com.lx.governance.agentplatform.model.PlatformTraceContext;
import com.lx.governance.agentplatform.runtime.PlatformContextProjector;
import com.lx.governance.aichat.config.AiChatAgentTaskProperties;
import com.lx.governance.aichat.dto.AgentTaskConstraints;
import com.lx.governance.aichat.dto.AgentTaskSource;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.DoctorAssistantTaskRequest;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.common.trace.Trace;
import org.springframework.stereotype.Component;

@Component
public class DoctorAssistantTaskRequestFactory {
    private final AiChatAgentTaskProperties taskProperties;
    private final PlatformContextProjector platformContextProjector;

    public DoctorAssistantTaskRequestFactory(AiChatAgentTaskProperties taskProperties,
            PlatformContextProjector platformContextProjector) {
        this.taskProperties = taskProperties;
        this.platformContextProjector = platformContextProjector;
    }

    public DoctorAssistantTaskRequest buildPatientDialogRequest(ChatRequest request, SessionContext sessionContext,
            UserProfileDTO profileSnapshot, LayeredMemories memorySnapshot, TaskTriggerDecision triggerDecision,
            String correlationId) {
        String convId = request != null ? request.getConversationId() : null;
        String customerId = request != null ? request.getCustomerId() : null;
        String msg = request != null ? request.getMessage() : null;
        return DoctorAssistantTaskRequest.builder()
                .taskType(triggerDecision != null ? triggerDecision.getTaskType() : null)
                .goal(resolveGoal(triggerDecision)).customerId(customerId).source(AgentTaskSource.PATIENT_DIALOG_AI_CHAT)
                .patientMessage(msg).conversationId(convId).correlationId(correlationId)
                .traceContext(PlatformTraceContext.builder().traceId(Trace.getOrCreate()).conversationId(convId).correlationId(correlationId).build())
                .platformContext(projectPlatformContext(buildPlatformContext(convId, customerId, msg, sessionContext, profileSnapshot, memorySnapshot, triggerDecision)))
                .sessionContext(sessionContext).profileSnapshot(profileSnapshot).memorySnapshot(memorySnapshot)
                .triggerDecision(triggerDecision).constraints(defaultConstraints(request)).build();
    }

    private String resolveGoal(TaskTriggerDecision d) {
        if (d != null && d.getSummary() != null && !d.getSummary().isBlank()) return d.getSummary();
        if (d != null && d.getTaskType() != null) return "处理任务: " + d.getTaskType().name();
        return "处理患者对话升级任务";
    }

    private PlatformContext projectPlatformContext(PlatformContext ctx) {
        if (platformContextProjector == null || ctx == null) return ctx;
        var t = taskProperties.getPlatformContext();
        return platformContextProjector.project(ctx, PlatformContextChannel.AGENT_INPUT,
                PlatformContextBudget.builder().maxFields(t.getMaxFields()).maxFieldChars(t.getMaxFieldChars())
                        .maxTotalChars(t.getMaxTotalChars()).maxEvidences(t.getMaxEvidences()).maxToolOutputs(t.getMaxToolOutputs()).build());
    }

    private PlatformContext buildPlatformContext(String convId, String customerId, String msg,
            SessionContext sessionContext, UserProfileDTO profileSnapshot, LayeredMemories memorySnapshot, TaskTriggerDecision triggerDecision) {
        var b = PlatformContext.builder().schemaVersion("platform-context/v1").channel(PlatformContextChannel.SERVICE_TRANSPORT)
                .contextId("ctx:" + (convId != null ? convId : "unknown")).conversationId(convId).customerId(customerId).doctorId(null);
        addField(b, "session_context", PlatformContextDomain.CONVERSATION_CONTEXT, PlatformContextVisibility.AGENT_INTERNAL, "AI_CHAT_SESSION_CONTEXT", sessionContext);
        addField(b, "profile_snapshot", PlatformContextDomain.USER_PROFILE_SNAPSHOT, PlatformContextVisibility.AGENT_INTERNAL, "PROFILE_SNAPSHOT", profileSnapshot);
        addField(b, "memory_snapshot", PlatformContextDomain.LAYERED_MEMORIES, PlatformContextVisibility.AGENT_INTERNAL, "AI_CHAT_MEMORY", memorySnapshot);
        addField(b, "trigger_decision", PlatformContextDomain.TASK_TRIGGER_DECISION, PlatformContextVisibility.AUDIT_ONLY, "TASK_TRIGGER_ROUTER", triggerDecision);
        addField(b, "patient_message", PlatformContextDomain.CONVERSATION_CONTEXT, PlatformContextVisibility.AGENT_INTERNAL, "PATIENT_MESSAGE", msg);
        return b.build();
    }

    private static void addField(PlatformContext.PlatformContextBuilder b, String key, PlatformContextDomain domain,
            PlatformContextVisibility vis, String source, Object value) {
        if (value != null) {
            b.field(PlatformContextField.builder().fieldKey(key).domain(domain).visibility(vis).source(source).value(value).build());
        }
    }

    private AgentTaskConstraints defaultConstraints(ChatRequest request) {
        String convId = request != null ? request.getConversationId() : "unknown";
        String msg = request != null && request.getMessage() != null ? request.getMessage() : "";
        return AgentTaskConstraints.builder()
                .patientVisibleResponseOnly(taskProperties.isPatientVisibleResponseOnly())
                .requireHumanReviewForHighRisk(taskProperties.isRequireHumanReviewForHighRisk())
                .requireEvidence(taskProperties.isRequireEvidence()).requireAuditTrail(taskProperties.isRequireAuditTrail())
                .fallbackToDirectChatOnFailure(taskProperties.isFallbackToDirectChatOnFailure())
                .timeoutMillis(taskProperties.getTimeoutMillis())
                .idempotencyKey("patient-dialog:" + convId + ":" + Integer.toHexString(msg.hashCode())).build();
    }
}
