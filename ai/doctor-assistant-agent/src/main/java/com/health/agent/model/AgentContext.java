package com.health.agent.model;

import com.alibaba.fastjson2.JSON;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentContext {
    private String customerId, doctorId, goal;
    @Builder.Default
    private Map<String, ContextEntry> slots = new LinkedHashMap<>();
    @Builder.Default
    private List<EvidenceRecord> evidenceRecords = new ArrayList<>();

    public static AgentContext initialize(String customerId, String doctorId, String goal) {
        return AgentContext.builder()
                .customerId(customerId).doctorId(doctorId).goal(goal)
                .slots(new LinkedHashMap<>()).evidenceRecords(new ArrayList<>()).build();
    }

    public static AgentContext empty() {
        return initialize(null, null, null);
    }

    public void putSlot(String key, Object value, String source) {
        putSlot(key, value, source, PlatformContextVisibility.AGENT_INTERNAL);
    }

    public void putSlot(String key, Object value, String source, PlatformContextVisibility visibility) {
        if (key == null || key.isBlank()) return;
        slots.put(key, ContextEntry.builder()
                .key(key).value(value).source(source)
                .visibility(visibility != null ? visibility : PlatformContextVisibility.AGENT_INTERNAL)
                .updatedAt(LocalDateTime.now()).build());
    }

    public void addEvidence(String toolName, String source, String summary, Object payload) {
        addEvidence(toolName, source, summary, payload, PlatformContextVisibility.AGENT_INTERNAL);
    }

    public void addEvidence(String toolName, String source, String summary, Object payload, PlatformContextVisibility visibility) {
        evidenceRecords.add(EvidenceRecord.builder()
                .toolName(toolName).source(source).summary(summary).payload(payload)
                .visibility(visibility != null ? visibility : PlatformContextVisibility.AGENT_INTERNAL)
                .recordedAt(LocalDateTime.now()).build());
    }

    public String toPromptSection() {
        return toPromptSection(12, 300, 2400);
    }

    public String toPromptSection(int maxSlots, int maxCharsPerSlot, int maxTotalChars) {
        if (slots == null || slots.isEmpty()) return "当前无已缓存状态。";
        int slotLimit = Math.max(1, maxSlots), totalLimit = Math.max(256, maxTotalChars);
        StringBuilder builder = new StringBuilder();
        int count = 0;
        for (Map.Entry<String, ContextEntry> entry : slots.entrySet()) {
            if (count >= slotLimit || builder.length() >= totalLimit) break;
            String serialized = JSON.toJSONString(entry.getValue().getValue());
            if (serialized.length() > maxCharsPerSlot) {
                serialized = serialized.substring(0, maxCharsPerSlot) + "...";
            }
            String line = "- " + entry.getKey() + ": " + serialized + '\n';
            if (builder.length() + line.length() > totalLimit) break;
            builder.append(line);
            count++;
        }
        return builder.toString().trim();
    }
}
