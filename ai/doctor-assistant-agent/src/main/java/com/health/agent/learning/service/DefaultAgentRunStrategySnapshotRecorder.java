package com.health.agent.learning.service;

import com.health.agent.learning.entity.AgentRunStrategySnapshotEntity;
import com.health.agent.learning.mapper.AgentRunStrategySnapshotMapper;
import com.health.agent.learning.model.AgentRunStrategySnapshot;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Optional;

import static com.health.agent.learning.service.LearningSupport.selectByRunId;
import static com.health.agent.learning.service.LearningSupport.isBlank;
import static com.health.agent.learning.service.LearningSupport.jsonOr;
import static com.health.agent.learning.service.LearningSupport.parseList;
import static com.health.agent.learning.service.LearningSupport.parseMap;
import static com.health.agent.learning.service.LearningSupport.val;

@Service
public class DefaultAgentRunStrategySnapshotRecorder implements AgentRunStrategySnapshotRecorder {
    private final AgentRunStrategySnapshotMapper mapper;

    public DefaultAgentRunStrategySnapshotRecorder(AgentRunStrategySnapshotMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void createOrUpdate(AgentRunStrategySnapshot snapshot) {
        if (snapshot == null || isBlank(snapshot.getRunId())) return;
        AgentRunStrategySnapshotEntity existing = selectByRunId(mapper, AgentRunStrategySnapshotEntity::getRunId, snapshot.getRunId()).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (existing == null) {
            AgentRunStrategySnapshotEntity entity = new AgentRunStrategySnapshotEntity();
            merge(entity, snapshot);
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            mapper.insert(entity);
            return;
        }
        merge(existing, snapshot);
        existing.setUpdatedAt(now);
        mapper.updateById(existing);
    }

    @Override
    public Optional<AgentRunStrategySnapshot> findByRunId(String runId) {
        return selectByRunId(mapper, AgentRunStrategySnapshotEntity::getRunId, runId).map(this::toModel);
    }

    private void merge(AgentRunStrategySnapshotEntity e, AgentRunStrategySnapshot s) {
        e.setRunId(val(e.getRunId(), s.getRunId()));
        e.setSessionId(val(e.getSessionId(), s.getSessionId()));
        e.setScene(val(e.getScene(), s.getScene()));
        e.setTaskType(val(e.getTaskType(), s.getTaskType()));
        e.setPromptVersion(val(e.getPromptVersion(), s.getPromptVersion()));
        e.setSelectorVersion(val(e.getSelectorVersion(), s.getSelectorVersion()));
        e.setSelectedAgentIdsJson(jsonOr(e.getSelectedAgentIdsJson(), s.getSelectedAgentIds()));
        e.setSelectionMode(val(e.getSelectionMode(), s.getSelectionMode()));
        e.setToolCatalogVersion(val(e.getToolCatalogVersion(), s.getToolCatalogVersion()));
        e.setToolSequenceJson(jsonOr(e.getToolSequenceJson(), s.getToolSequence()));
        e.setMemoryProfileJson(jsonOr(e.getMemoryProfileJson(), s.getMemoryProfile()));
        e.setMemoryRetrievalCount(val(e.getMemoryRetrievalCount(), s.getMemoryRetrievalCount()));
        e.setMemoryRerankApplied(val(e.getMemoryRerankApplied(), s.getMemoryRerankApplied()));
        e.setDegradationLevel(val(e.getDegradationLevel(), s.getDegradationLevel()));
        e.setParallelEnabled(val(e.getParallelEnabled(), s.getParallelEnabled()));
        e.setFallbackAllowed(val(e.getFallbackAllowed(), s.getFallbackAllowed()));
        e.setTimeoutMillis(val(e.getTimeoutMillis(), s.getTimeoutMillis()));
        e.setPatientVisibleOnly(val(e.getPatientVisibleOnly(), s.getPatientVisibleOnly()));
    }

    private AgentRunStrategySnapshot toModel(AgentRunStrategySnapshotEntity e) {
        return AgentRunStrategySnapshot.builder()
                .runId(e.getRunId()).sessionId(e.getSessionId()).scene(e.getScene()).taskType(e.getTaskType())
                .promptVersion(e.getPromptVersion()).selectorVersion(e.getSelectorVersion())
                .selectedAgentIds(parseList(e.getSelectedAgentIdsJson())).selectionMode(e.getSelectionMode())
                .toolCatalogVersion(e.getToolCatalogVersion()).toolSequence(parseList(e.getToolSequenceJson()))
                .memoryProfile(parseMap(e.getMemoryProfileJson(), null))
                .memoryRetrievalCount(e.getMemoryRetrievalCount()).memoryRerankApplied(e.getMemoryRerankApplied())
                .degradationLevel(e.getDegradationLevel()).parallelEnabled(e.getParallelEnabled())
                .fallbackAllowed(e.getFallbackAllowed()).timeoutMillis(e.getTimeoutMillis())
                .patientVisibleOnly(e.getPatientVisibleOnly()).build();
    }
}
