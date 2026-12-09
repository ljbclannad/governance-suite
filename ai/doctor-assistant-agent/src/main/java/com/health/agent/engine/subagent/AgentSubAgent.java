package com.health.agent.engine.subagent;

import com.lx.governance.agentplatform.model.PlatformContextVisibility;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public interface AgentSubAgent {
    Set<String> COMMON_SLOTS = Set.of(
            "patient_task_request", "session_context", "profile_snapshot", "patient_profile",
            "memory_snapshot", "chat_history", "recent_follow_up_signals", "patient_message",
            "weight_history", "prescription_history", "last_tool_result");

    static Set<String> slotsWith(String... extra) {
        Set<String> all = new HashSet<>(COMMON_SLOTS);
        all.addAll(Arrays.asList(extra));
        return Set.copyOf(all);
    }

    default String agentId() { return "doctor." + name(); }
    String name();
    String responsibility();
    default List<String> preferredToolNames() { return List.of(); }
    default Set<String> visibleSlotKeys() { return Set.of(); }
    default Set<PlatformContextVisibility> visibleVisibilities() {
        return Set.of(PlatformContextVisibility.AGENT_INTERNAL, PlatformContextVisibility.DOCTOR_VISIBLE);
    }
}
