package com.health.agent.learning.service;

import com.health.agent.learning.entity.AgentRunOutcomeEntity;
import com.health.agent.learning.enums.AgentOutcomeLabel;
import com.health.agent.learning.mapper.AgentRunOutcomeMapper;
import com.health.agent.learning.model.AgentRunOutcome;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Optional;

import static com.health.agent.learning.service.LearningSupport.selectByRunId;
import static com.health.agent.learning.service.LearningSupport.isBlank;
import static com.health.agent.learning.service.LearningSupport.val;

@Service
public class DefaultAgentOutcomeRecorder implements AgentOutcomeRecorder {
    private final AgentRunOutcomeMapper mapper;

    public DefaultAgentOutcomeRecorder(AgentRunOutcomeMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void createOrUpdate(AgentRunOutcome outcome) {
        if (outcome == null || isBlank(outcome.getRunId())) return;
        AgentRunOutcomeEntity existing = selectByRunId(mapper, AgentRunOutcomeEntity::getRunId, outcome.getRunId()).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (existing == null) {
            AgentRunOutcomeEntity entity = new AgentRunOutcomeEntity();
            merge(entity, outcome);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            mapper.insert(entity);
            return;
        }
        merge(existing, outcome);
        existing.setUpdatedAt(now);
        mapper.updateById(existing);
    }

    @Override
    public Optional<AgentRunOutcome> findByRunId(String runId) {
        return selectByRunId(mapper, AgentRunOutcomeEntity::getRunId, runId).map(this::toModel);
    }

    private void merge(AgentRunOutcomeEntity e, AgentRunOutcome o) {
        e.setRunId(val(e.getRunId(), o.getRunId()));
        e.setSessionId(val(e.getSessionId(), o.getSessionId()));
        e.setScene(val(e.getScene(), o.getScene()));
        e.setTaskType(val(e.getTaskType(), o.getTaskType()));
        e.setCustomerId(val(e.getCustomerId(), o.getCustomerId()));
        e.setDoctorId(val(e.getDoctorId(), o.getDoctorId()));
        e.setFinalStatus(val(e.getFinalStatus(), o.getFinalStatus()));
        e.setOutcomeLabel(o.getOutcomeLabel() != null ? o.getOutcomeLabel().name() : e.getOutcomeLabel());
        e.setFallbackUsed(val(e.getFallbackUsed(), o.getFallbackUsed()));
        e.setManualReviewRequired(val(e.getManualReviewRequired(), o.getManualReviewRequired()));
        e.setManualOverride(val(e.getManualOverride(), o.getManualOverride()));
        e.setDoctorAccepted(val(e.getDoctorAccepted(), o.getDoctorAccepted()));
        e.setDoctorRejected(val(e.getDoctorRejected(), o.getDoctorRejected()));
        e.setEvidenceSufficient(val(e.getEvidenceSufficient(), o.getEvidenceSufficient()));
        e.setToolErrorCount(val(e.getToolErrorCount(), o.getToolErrorCount()));
        e.setRetryCount(val(e.getRetryCount(), o.getRetryCount()));
        e.setDurationMs(val(e.getDurationMs(), o.getDurationMs()));
        e.setErrorCode(val(e.getErrorCode(), o.getErrorCode()));
        e.setErrorMessage(val(e.getErrorMessage(), o.getErrorMessage()));
    }

    private AgentRunOutcome toModel(AgentRunOutcomeEntity e) {
        return AgentRunOutcome.builder()
                .runId(e.getRunId()).sessionId(e.getSessionId()).scene(e.getScene()).taskType(e.getTaskType())
                .customerId(e.getCustomerId()).doctorId(e.getDoctorId()).finalStatus(e.getFinalStatus())
                .outcomeLabel(e.getOutcomeLabel() != null ? AgentOutcomeLabel.valueOf(e.getOutcomeLabel()) : null)
                .fallbackUsed(e.getFallbackUsed()).manualReviewRequired(e.getManualReviewRequired())
                .manualOverride(e.getManualOverride()).doctorAccepted(e.getDoctorAccepted())
                .doctorRejected(e.getDoctorRejected()).evidenceSufficient(e.getEvidenceSufficient())
                .toolErrorCount(e.getToolErrorCount()).retryCount(e.getRetryCount()).durationMs(e.getDurationMs())
                .errorCode(e.getErrorCode()).errorMessage(e.getErrorMessage()).build();
    }
}
