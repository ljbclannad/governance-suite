package com.health.agent.tool;

import com.health.agent.model.ToolEvidence;
import com.health.agent.model.ToolExecutionOutput;
import com.lx.governance.agentplatform.model.PlatformContextEvidence;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import com.lx.governance.agentplatform.model.PlatformToolOutput;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class PlatformToolOutputAdapter {
    public PlatformToolOutput toPlatformOutput(String toolName, String defaultSummary, Object rawOutput, String fallbackSlotKey) {
        if (rawOutput instanceof PlatformToolOutput out) {
            String summary = out.getSummary() != null ? out.getSummary() : defaultSummary;
            var b = out.toBuilder()
                    .toolName(out.getToolName() != null ? out.getToolName() : toolName)
                    .summary(summary)
                    .visibility(out.getVisibility() != null ? out.getVisibility() : PlatformContextVisibility.AGENT_INTERNAL)
                    .stateUpdates(resolveStateUpdates(out.getStateUpdates(), fallbackSlotKey, out.getData()));
            if (out.getEvidences() == null || out.getEvidences().isEmpty()) {
                b.evidences(List.of(evidence(toolName, "TOOL_OUTPUT", summary, out.getData())));
            }
            return b.build();
        }
        if (rawOutput instanceof ToolExecutionOutput out) {
            var b = PlatformToolOutput.builder().toolName(toolName)
                    .summary(out.getSummary() != null ? out.getSummary() : defaultSummary)
                    .visibility(PlatformContextVisibility.AGENT_INTERNAL).data(out.getData())
                    .stateUpdates(resolveStateUpdates(out.getStateUpdates(), fallbackSlotKey, out.getData()));
            if (out.getEvidence() != null) {
                for (ToolEvidence ev : out.getEvidence()) {
                    if (ev != null) b.evidence(evidence(toolName, ev.getSource(), ev.getSummary(), ev.getPayload()));
                }
            }
            return b.build();
        }
        return PlatformToolOutput.builder().toolName(toolName).summary(defaultSummary)
                .visibility(PlatformContextVisibility.AGENT_INTERNAL).data(rawOutput)
                .stateUpdates(resolveStateUpdates(null, fallbackSlotKey, rawOutput))
                .evidence(evidence(toolName, "TOOL_OUTPUT", defaultSummary, rawOutput)).build();
    }

    private PlatformContextEvidence evidence(String toolName, String source, String summary, Object payload) {
        return PlatformContextEvidence.builder().evidenceKey(toolName).source(source).summary(summary)
                .visibility(PlatformContextVisibility.AGENT_INTERNAL).payload(payload).build();
    }

    private Map<String, Object> resolveStateUpdates(Map<String, Object> existing, String fallbackKey, Object data) {
        if (existing != null && !existing.isEmpty()) return new LinkedHashMap<>(existing);
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put(fallbackKey, data);
        return updates;
    }
}
