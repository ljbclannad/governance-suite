package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.runtime.PlatformAgentResponse;
import com.lx.governance.agentplatform.runtime.PlatformPendingReviewSnapshot;
import com.lx.governance.agentplatform.runtime.PlatformRouteDecision;
import com.lx.governance.agentplatform.runtime.PlatformRouteRuntime;
import com.lx.governance.agentplatform.runtime.PlatformRouteTarget;
import com.lx.governance.aichat.config.AiChatAgentRouteProperties;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.DoctorAssistantTaskResponse;
import com.lx.governance.aichat.dto.DoctorAssistantTaskStatus;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AgentConversationRouteRuntime {
    private final AgentDispatchPolicy agentDispatchPolicy;
    private final PlatformRouteRuntime platformRouteRuntime;

    @Autowired
    public AgentConversationRouteRuntime(AgentDispatchPolicy agentDispatchPolicy, AiChatAgentRouteProperties props) {
        this(agentDispatchPolicy, props != null && props.isAutoFallbackToDirectChat(),
                props != null ? props.getPendingReviewShortCircuitWindowMs() : 600_000L);
    }

    public AgentConversationRouteRuntime(AgentDispatchPolicy agentDispatchPolicy, boolean autoFallbackToDirectChat,
            long pendingReviewWindowMillis) {
        this.agentDispatchPolicy = agentDispatchPolicy;
        this.platformRouteRuntime = new PlatformRouteRuntime(autoFallbackToDirectChat, pendingReviewWindowMillis);
    }

    public PlatformRouteDecision evaluateInvocation(ChatRequest req, SessionContext ctx, TaskTriggerDecision trigger) {
        AgentDispatchPolicy.Decision decision = agentDispatchPolicy.evaluate(req, ctx, trigger);
        PlatformPendingReviewSnapshot snapshot = (ctx == null || ctx.getLastAgentPendingTaskId() == null) ? null
                : PlatformPendingReviewSnapshot.builder().reviewStatus(ctx.getLastAgentReviewStatus()).lastOutcomeAt(ctx.getLastAgentOutcomeAt()).build();
        return platformRouteRuntime.evaluateInvocation(snapshot, decision.invokeAgent(), decision.reason());
    }

    public PlatformRouteDecision evaluateAgentResponse(DoctorAssistantTaskResponse res) {
        if (res != null && "DOCTOR_NOT_ASSIGNED".equals(res.getFallbackReason()) && res.getPatientSafeReply() != null) {
            return new PlatformRouteDecision(PlatformRouteTarget.AGENT, false, "doctor_not_assigned");
        }
        PlatformAgentResponse adapted = res == null ? null : PlatformAgentResponse.builder()
                .skipped(res.getStatus() == DoctorAssistantTaskStatus.SKIPPED).error(res.getStatus() == DoctorAssistantTaskStatus.ERROR)
                .userVisibleReply(res.getPatientSafeReply()).build();
        return platformRouteRuntime.evaluateAgentResponse(adapted);
    }

    public PlatformRouteDecision fallbackDecision(String reason) { return platformRouteRuntime.fallbackDecision(reason); }
}
