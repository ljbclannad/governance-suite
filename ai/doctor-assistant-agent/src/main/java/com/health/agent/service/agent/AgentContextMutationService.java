package com.health.agent.service.agent;

import com.alibaba.fastjson2.JSON;
import com.health.agent.model.ActionDecision;
import com.health.agent.model.ActionResult;
import com.health.agent.model.AgentContext;
import com.health.agent.model.ToolExecutionOutput;
import com.health.agent.tool.ToolRegistry;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import com.lx.governance.agentplatform.model.PlatformToolError;
import com.lx.governance.agentplatform.model.PlatformToolOutput;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class AgentContextMutationService {
    public String formatObservation(ActionResult result) {
        if (result != null && result.getOutput() instanceof PlatformToolError err) return JSON.toJSONString(err);
        if (result != null && result.isSuccess()) return JSON.toJSONString(result.getOutput());
        return "Error: " + (result != null ? result.getErrorMessage() : "unknown");
    }

    public void applyActionResult(AgentContext context, ActionDecision action, ActionResult result, String observation) {
        if (context == null || action == null) return;
        String tool = action.getToolName();
        Object payload = result != null ? result.getOutput() : observation;
        if (payload instanceof PlatformToolOutput out) {
            PlatformContextVisibility vis = out.getVisibility() != null ? out.getVisibility() : PlatformContextVisibility.AGENT_INTERNAL;
            if (out.getStateUpdates() != null) out.getStateUpdates().forEach((k, v) -> context.putSlot(k, v, tool, vis));
            if (out.getEvidences() != null) {
                out.getEvidences().forEach(ev -> context.addEvidence(tool, ev.getSource(), ev.getSummary(), ev.getPayload(),
                        ev.getVisibility() != null ? ev.getVisibility() : PlatformContextVisibility.AGENT_INTERNAL));
            }
        } else if (payload instanceof ToolExecutionOutput out) {
            if (out.getStateUpdates() != null) out.getStateUpdates().forEach((k, v) -> context.putSlot(k, v, tool));
            if (out.getEvidence() != null) out.getEvidence().forEach(ev -> context.addEvidence(tool, ev.getSource(), ev.getSummary(), ev.getPayload()));
        } else {
            context.putSlot(ToolRegistry.resolveContextSlot(tool), payload, tool);
            context.addEvidence(tool, "TOOL_OUTPUT", observation, payload);
        }
        Map<String, Object> last = new LinkedHashMap<>();
        last.put("toolName", tool); last.put("input", action.getInput()); last.put("observation", observation);
        context.putSlot("last_tool_result", last, tool);
    }
}
