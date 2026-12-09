package com.lx.governance.aichat.service;

import com.lx.governance.agentplatform.model.PlatformDispatchContext;
import com.lx.governance.agentplatform.model.PlatformDispatchDecision;
import com.lx.governance.agentplatform.runtime.PlatformDispatchPolicyEngine;
import com.lx.governance.aichat.config.AiChatAgentRouteProperties;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.TaskTriggerDecision;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class AgentDispatchPolicy {
    private final PlatformDispatchPolicyEngine platformDispatchPolicyEngine;

    @Autowired
    public AgentDispatchPolicy(AiChatAgentRouteProperties props) {
        this(new PlatformDispatchPolicyEngine(
                props != null ? props.getEnabledTaskTypes() : List.of(),
                props != null ? props.getEnabledGroupIds() : List.of(),
                props != null ? props.getEnabledUserIds() : List.of(),
                props != null ? props.getEnabledTenantIds() : List.of(),
                props != null ? props.getEnabledAgentVersions() : List.of(),
                props != null && props.isCircuitBreakerOpen()));
    }

    AgentDispatchPolicy(PlatformDispatchPolicyEngine platformDispatchPolicyEngine) {
        this.platformDispatchPolicyEngine = platformDispatchPolicyEngine;
    }

    public Decision evaluate(ChatRequest req, SessionContext ctx, TaskTriggerDecision trigger) {
        String taskType = trigger != null && trigger.getTaskType() != null ? trigger.getTaskType().name() : "NONE";
        String userId = hasText(req != null ? req.getUserId() : null) ? req.getUserId()
                : hasText(ctx != null ? ctx.getUserId() : null) ? ctx.getUserId() : (req != null ? req.getCustomerId() : null);
        Object version = ctx != null && ctx.getExtractedData() != null ? ctx.getExtractedData().get("agentVersion") : null;
        PlatformDispatchDecision decision = platformDispatchPolicyEngine.evaluate(PlatformDispatchContext.builder()
                .taskType(taskType)
                .groupId(req != null ? req.getGroupId() : ctx != null ? ctx.getGroupId() : null)
                .userId(userId)
                .tenantId(req != null ? req.getTenantId() : ctx != null ? ctx.getTenantId() : null)
                .agentVersion(version != null ? String.valueOf(version) : null)
                .build());
        return new Decision(decision.isAllowed(), decision.getReason());
    }

    private static boolean hasText(String s) { return s != null && !s.isBlank(); }

    public record Decision(boolean invokeAgent, String reason) {}
}
