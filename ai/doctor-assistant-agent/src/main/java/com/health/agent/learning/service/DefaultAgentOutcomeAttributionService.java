package com.health.agent.learning.service;

import com.health.agent.learning.entity.AgentOutcomeAttributionEntity;
import com.health.agent.learning.enums.AgentOutcomeLabel;
import com.health.agent.learning.enums.AgentPrimaryCause;
import com.health.agent.learning.mapper.AgentOutcomeAttributionMapper;
import com.health.agent.learning.model.AgentOutcomeAttribution;
import com.health.agent.learning.model.AgentRunOutcome;
import com.health.agent.learning.model.AgentRunStrategySnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static com.health.agent.learning.service.LearningSupport.selectByRunId;
import static com.health.agent.learning.service.LearningSupport.isBlank;
import static com.health.agent.learning.service.LearningSupport.jsonOr;
import static com.health.agent.learning.service.LearningSupport.parseList;
import static com.health.agent.learning.service.LearningSupport.parseMap;
import static com.health.agent.learning.service.LearningSupport.val;

@Service
@RequiredArgsConstructor
public class DefaultAgentOutcomeAttributionService implements AgentOutcomeAttributionService {
    private static final Map<AgentPrimaryCause, Double> CONFIDENCE_DEFAULTS = Map.of(
            AgentPrimaryCause.HUMAN_REJECTED, 0.99D, AgentPrimaryCause.RUNTIME_TIMEOUT, 0.95D,
            AgentPrimaryCause.TOOL_UNRELIABLE, 0.88D, AgentPrimaryCause.PROMPT_WEAK, 0.90D,
            AgentPrimaryCause.ROUTING_WEAK, 0.72D, AgentPrimaryCause.MEMORY_MISSING, 0.78D,
            AgentPrimaryCause.MEMORY_NOISE, 0.68D);

    private final AgentOutcomeAttributionMapper mapper;
    private final AgentOutcomeRecorder outcomeRecorder;
    private final AgentRunStrategySnapshotRecorder strategySnapshotRecorder;

    @Override
    public void createOrUpdate(AgentOutcomeAttribution attribution) {
        if (attribution == null || isBlank(attribution.getRunId())) return;
        AgentOutcomeAttributionEntity existing = selectByRunId(mapper, AgentOutcomeAttributionEntity::getRunId, attribution.getRunId()).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        AgentOutcomeAttributionEntity entity = existing != null ? existing : new AgentOutcomeAttributionEntity();
        merge(entity, attribution);
        if (existing == null) entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        if (existing == null) mapper.insert(entity);
        else mapper.updateById(entity);
    }

    @Override
    public Optional<AgentOutcomeAttribution> findByRunId(String runId) {
        return selectByRunId(mapper, AgentOutcomeAttributionEntity::getRunId, runId).map(this::toModel);
    }

    @Override
    public Optional<AgentOutcomeAttribution> recompute(String runId) {
        if (isBlank(runId) || outcomeRecorder == null) return Optional.empty();
        AgentRunOutcome outcome = outcomeRecorder.findByRunId(runId).orElse(null);
        if (outcome == null) return Optional.empty();
        AgentRunStrategySnapshot snapshot = strategySnapshotRecorder != null ? strategySnapshotRecorder.findByRunId(runId).orElse(null) : null;
        AgentPrimaryCause primaryCause = resolvePrimaryCause(outcome, snapshot);
        List<String> secondary = resolveSecondaryCauses(primaryCause, outcome, snapshot);
        AgentOutcomeAttribution attribution = AgentOutcomeAttribution.builder()
                .runId(outcome.getRunId()).sessionId(outcome.getSessionId())
                .scene(val(snapshot != null ? snapshot.getScene() : null, outcome.getScene()))
                .taskType(val(snapshot != null ? snapshot.getTaskType() : null, outcome.getTaskType()))
                .primaryCause(primaryCause).secondaryCauses(secondary)
                .confidence(resolveConfidence(primaryCause, outcome, snapshot))
                .evidenceSummary(buildEvidenceSummary(outcome, snapshot, primaryCause, secondary)).build();
        createOrUpdate(attribution);
        return Optional.of(attribution);
    }

    private void merge(AgentOutcomeAttributionEntity e, AgentOutcomeAttribution a) {
        e.setRunId(val(e.getRunId(), a.getRunId()));
        e.setSessionId(val(e.getSessionId(), a.getSessionId()));
        e.setScene(val(e.getScene(), a.getScene()));
        e.setTaskType(val(e.getTaskType(), a.getTaskType()));
        e.setPrimaryCause(a.getPrimaryCause() != null ? a.getPrimaryCause().name() : e.getPrimaryCause());
        e.setSecondaryCausesJson(jsonOr(e.getSecondaryCausesJson(), a.getSecondaryCauses()));
        e.setConfidence(val(e.getConfidence(), a.getConfidence()));
        e.setEvidenceSummaryJson(jsonOr(e.getEvidenceSummaryJson(), a.getEvidenceSummary()));
    }

    private AgentOutcomeAttribution toModel(AgentOutcomeAttributionEntity e) {
        return AgentOutcomeAttribution.builder()
                .runId(e.getRunId()).sessionId(e.getSessionId()).scene(e.getScene()).taskType(e.getTaskType())
                .primaryCause(e.getPrimaryCause() != null ? AgentPrimaryCause.valueOf(e.getPrimaryCause()) : null)
                .secondaryCauses(parseList(e.getSecondaryCausesJson()))
                .confidence(e.getConfidence()).evidenceSummary(parseMap(e.getEvidenceSummaryJson(), Map.of())).build();
    }

    private AgentPrimaryCause resolvePrimaryCause(AgentRunOutcome o, AgentRunStrategySnapshot s) {
        String code = o.getErrorCode() == null ? "" : o.getErrorCode().toLowerCase();
        String msg = o.getErrorMessage() == null ? "" : o.getErrorMessage().toLowerCase();
        AgentOutcomeLabel label = o.getOutcomeLabel();
        if (Boolean.TRUE.equals(o.getDoctorRejected())) return AgentPrimaryCause.HUMAN_REJECTED;
        if (label == AgentOutcomeLabel.FAILED_TIMEOUT || code.contains("timeout") || msg.contains("timeout") || msg.contains("超时")) {
            return AgentPrimaryCause.RUNTIME_TIMEOUT;
        }
        if (label == AgentOutcomeLabel.FAILED_TOOL_ERROR || nonNeg(o.getToolErrorCount()) > 0 || code.contains("tool") || msg.contains("tool")) {
            return AgentPrimaryCause.TOOL_UNRELIABLE;
        }
        if (label == AgentOutcomeLabel.FAILED_PROTOCOL_ERROR || msg.contains("协议") || msg.contains("json")) {
            return AgentPrimaryCause.PROMPT_WEAK;
        }
        if (Boolean.FALSE.equals(o.getEvidenceSufficient()) || label == AgentOutcomeLabel.MANUAL_REVIEW_REQUIRED || isEvidenceLight(s)) {
            return AgentPrimaryCause.INSUFFICIENT_EVIDENCE;
        }
        if (isRoutingWeak(s)) return AgentPrimaryCause.ROUTING_WEAK;
        if (isMemoryMissing(s)) return AgentPrimaryCause.MEMORY_MISSING;
        if (isMemoryNoise(s)) return AgentPrimaryCause.MEMORY_NOISE;
        if (label == AgentOutcomeLabel.SUCCESS_WITH_FALLBACK) {
            return isRoutingWeak(s) ? AgentPrimaryCause.ROUTING_WEAK : AgentPrimaryCause.PROMPT_WEAK;
        }
        return AgentPrimaryCause.UNKNOWN;
    }

    private List<String> resolveSecondaryCauses(AgentPrimaryCause primary, AgentRunOutcome o, AgentRunStrategySnapshot s) {
        List<String> secondary = new ArrayList<>();
        addSecondary(secondary, primary, isRoutingWeak(s), AgentPrimaryCause.ROUTING_WEAK);
        addSecondary(secondary, primary, isMemoryMissing(s), AgentPrimaryCause.MEMORY_MISSING);
        addSecondary(secondary, primary, isMemoryNoise(s), AgentPrimaryCause.MEMORY_NOISE);
        addSecondary(secondary, primary, Boolean.FALSE.equals(o.getEvidenceSufficient()) || isEvidenceLight(s), AgentPrimaryCause.INSUFFICIENT_EVIDENCE);
        addSecondary(secondary, primary, o.getOutcomeLabel() == AgentOutcomeLabel.FAILED_PROTOCOL_ERROR, AgentPrimaryCause.PROMPT_WEAK);
        addSecondary(secondary, primary, o.getOutcomeLabel() == AgentOutcomeLabel.FAILED_TOOL_ERROR || nonNeg(o.getToolErrorCount()) > 0, AgentPrimaryCause.TOOL_UNRELIABLE);
        return secondary;
    }

    private void addSecondary(List<String> list, AgentPrimaryCause primary, boolean cond, AgentPrimaryCause cause) {
        if (cond && cause != primary && !list.contains(cause.name())) list.add(cause.name());
    }

    private Double resolveConfidence(AgentPrimaryCause primary, AgentRunOutcome o, AgentRunStrategySnapshot s) {
        if (primary == AgentPrimaryCause.INSUFFICIENT_EVIDENCE) return isEvidenceLight(s) ? 0.84D : 0.76D;
        if (primary == AgentPrimaryCause.UNKNOWN) return o.getOutcomeLabel() == AgentOutcomeLabel.SUCCESS ? 0.40D : 0.55D;
        return CONFIDENCE_DEFAULTS.get(primary);
    }

    private Map<String, Object> buildEvidenceSummary(AgentRunOutcome o, AgentRunStrategySnapshot s,
                                                     AgentPrimaryCause primary, List<String> secondary) {
        Map<String, Object> ev = new LinkedHashMap<>();
        ev.put("outcomeLabel", o.getOutcomeLabel() != null ? o.getOutcomeLabel().name() : null);
        ev.put("finalStatus", o.getFinalStatus());
        ev.put("errorCode", o.getErrorCode());
        ev.put("errorMessage", o.getErrorMessage());
        ev.put("fallbackUsed", o.getFallbackUsed());
        ev.put("manualReviewRequired", o.getManualReviewRequired());
        ev.put("doctorRejected", o.getDoctorRejected());
        ev.put("toolErrorCount", o.getToolErrorCount());
        ev.put("promptVersion", s != null ? s.getPromptVersion() : null);
        ev.put("selectorVersion", s != null ? s.getSelectorVersion() : null);
        ev.put("selectedAgentIds", s != null ? s.getSelectedAgentIds() : List.of());
        ev.put("toolSequence", s != null ? s.getToolSequence() : List.of());
        ev.put("memoryRetrievalCount", s != null ? s.getMemoryRetrievalCount() : null);
        ev.put("primaryCause", primary.name());
        ev.put("secondaryCauses", secondary);
        return ev;
    }

    private boolean isRoutingWeak(AgentRunStrategySnapshot s) {
        if (s == null || s.getSelectedAgentIds() == null || s.getSelectedAgentIds().isEmpty()) return false;
        Set<String> selected = new LinkedHashSet<>();
        s.getSelectedAgentIds().stream().filter(v -> !isBlank(v)).forEach(selected::add);
        boolean careOnly = selected.size() == 1 && selected.contains("doctor.CarePlanningAgent");
        return careOnly && (s.getToolSequence() == null || s.getToolSequence().isEmpty());
    }

    private boolean isMemoryMissing(AgentRunStrategySnapshot s) {
        if (s == null || s.getMemoryProfile() == null) return true;
        Map<String, Object> p = s.getMemoryProfile();
        return !asBool(p.get("hasMemorySnapshot")) && !asBool(p.get("hasChatHistory")) && !asBool(p.get("hasProfileSnapshot"));
    }

    private boolean isMemoryNoise(AgentRunStrategySnapshot s) {
        return s != null && nonNeg(s.getMemoryRetrievalCount()) >= 8
                && s.getMemoryProfile() != null && asBool(s.getMemoryProfile().get("hasLongTermMemories"));
    }

    private boolean isEvidenceLight(AgentRunStrategySnapshot s) {
        return s == null || ((s.getToolSequence() == null || s.getToolSequence().isEmpty()) && nonNeg(s.getMemoryRetrievalCount()) == 0);
    }

    private boolean asBool(Object v) { return v instanceof Boolean b && b; }
    private int nonNeg(Integer v) { return v != null ? v : 0; }
}
