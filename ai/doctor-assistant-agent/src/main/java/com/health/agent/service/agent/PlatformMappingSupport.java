package com.health.agent.service.agent;

import com.health.agent.model.PendingTask;
import com.lx.governance.agentplatform.model.ApprovalStatus;
import com.lx.governance.agentplatform.model.ApprovalTask;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

final class PlatformMappingSupport {
    private PlatformMappingSupport() {}

    static ApprovalStatus toApprovalStatus(String status) {
        if (status == null || status.isBlank()) return ApprovalStatus.PENDING;
        try { return ApprovalStatus.valueOf(status); } catch (IllegalArgumentException ignore) { return ApprovalStatus.PENDING; }
    }

    static Long toEpochMillis(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    static ApprovalTask toApprovalTask(PendingTask t) {
        return ApprovalTask.builder()
                .approvalTaskId(t.getId() != null ? String.valueOf(t.getId()) : null)
                .runId(t.getAgentSessionId()).taskKey(t.getToolName()).taskName(t.getToolDescription())
                .reason(t.getReason()).assigneeId(t.getDoctorId()).status(toApprovalStatus(t.getStatus()))
                .createdAt(toEpochMillis(t.getCreatedAt())).expireAt(toEpochMillis(t.getExpireAt())).build();
    }

    static Map<String, Object> payloadOf(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i] != null && kv[i + 1] != null) map.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return map;
    }

    static Map<String, Object> linkedMap(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) map.put((String) kv[i], kv[i + 1]);
        return map;
    }
}
