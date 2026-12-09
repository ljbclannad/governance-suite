package com.health.agent.service.agent;

import com.health.agent.config.DoctorSafetyProperties;
import com.health.agent.model.AgentContext;
import com.health.agent.model.ContextEntry;
import com.health.agent.model.EvidenceRecord;
import com.lx.governance.agentplatform.model.PlatformContextVisibility;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class ContextEvidenceRetentionService {
    private final DoctorSafetyProperties safetyProperties;

    public ContextEvidenceRetentionService(DoctorSafetyProperties safetyProperties) {
        this.safetyProperties = safetyProperties != null ? safetyProperties : new DoctorSafetyProperties();
    }

    public AgentContext retainForPersistence(AgentContext context) {
        if (context == null || safetyProperties.getEvidenceRetention() == null || !safetyProperties.getEvidenceRetention().isEnabled()) {
            return context;
        }
        AgentContext retained = AgentContext.initialize(context.getCustomerId(), context.getDoctorId(), context.getGoal());
        if (context.getSlots() != null) {
            for (Map.Entry<String, ContextEntry> e : context.getSlots().entrySet()) {
                if (e.getValue() != null) {
                    retained.putSlot(e.getKey(), e.getValue().getValue(), e.getValue().getSource(), e.getValue().getVisibility());
                }
            }
        }
        var cfg = safetyProperties.getEvidenceRetention();
        List<EvidenceRecord> original = context.getEvidenceRecords() != null ? context.getEvidenceRecords() : List.of();
        int maxRecords = Math.max(1, cfg.getMaxRecords());
        int start = Math.max(0, original.size() - maxRecords);
        List<EvidenceRecord> window = original.subList(start, original.size());
        int payloadStart = Math.max(0, window.size() - Math.max(0, cfg.getMaxPayloadRecords()));
        int maxSummaryChars = Math.max(1, cfg.getMaxSummaryChars());
        for (int i = 0; i < window.size(); i++) {
            EvidenceRecord r = window.get(i);
            if (r == null) continue;
            boolean keepPayload = i >= payloadStart
                    && (r.getVisibility() != PlatformContextVisibility.AUDIT_ONLY || cfg.isKeepAuditOnlyPayload());
            String s = r.getSummary();
            String sum = (s != null && s.length() > maxSummaryChars) ? s.substring(0, maxSummaryChars) + "..." : s;
            retained.addEvidence(r.getToolName(), r.getSource(), sum, keepPayload ? r.getPayload() : null, r.getVisibility());
        }
        return retained;
    }
}
