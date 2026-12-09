package com.health.agent.tool;

import com.lx.governance.agentplatform.model.AgentAccessContext;
import com.lx.governance.agentplatform.model.ToolDefinition;

import java.util.List;

public final class ToolAccessPolicy {
    private ToolAccessPolicy() {}

    public static boolean allows(ToolDefinition def, AgentAccessContext ctx) {
        return def == null || (matches(def.getVisibleGroupIds(), ctx != null ? ctx.getGroupId() : null)
                && matches(def.getVisibleUserIds(), ctx != null ? ctx.getUserId() : null)
                && matches(def.getVisibleTenantIds(), ctx != null ? ctx.getTenantId() : null));
    }

    private static boolean matches(List<String> allowed, String value) {
        return allowed == null || allowed.isEmpty() || (value != null && !value.isBlank() && allowed.contains(value));
    }
}
