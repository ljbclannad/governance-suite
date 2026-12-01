package com.health.agent.service.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.health.agent.client.KnowledgeBaseClient;
import com.health.agent.dto.kb.KbSearchResult;
import com.health.agent.mapper.HealthKnowledgeMapper;
import com.health.agent.metrics.AgentMetrics;
import com.health.agent.model.HealthKnowledge;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class HealthKnowledgeServiceTest {

    @Test
    void shouldPreferKnowledgeBaseResultsWhenAvailable() throws Exception {
        KnowledgeBaseClient client = mock(KnowledgeBaseClient.class);
        when(client.isEnabled()).thenReturn(true);

        KbSearchResult result = new KbSearchResult();
        result.setTitle("高血压运动建议");
        result.setMetadata(Map.of("sourceMetadata", Map.of("publisher", "合成机构", "pageStart", 4)));
        result.setContent("建议每周进行中等强度有氧运动。");
        result.setTags("运动,高血压");
        result.setSource("kb");
        result.setTrustLevel("HIGH");
        result.setHitReason("hybrid");
        result.setScore(0.91);
        result.setApplicableScope("doctor_assistant");
        when(client.searchMedicalKnowledge("高血压运动", 3, null, null, null, null))
                .thenReturn(List.of(result));

        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        HealthKnowledgeService service = new HealthKnowledgeService(client, new AgentMetrics(meterRegistry));

        List<HealthKnowledge> knowledgeList = service.getByTopic("高血压运动", 3);

        assertEquals(1, knowledgeList.size());
        assertEquals("高血压运动建议", knowledgeList.get(0).getTitle());
        assertEquals(HealthKnowledge.CategoryEnum.EXERCISE.name(), knowledgeList.get(0).getCategory());
        assertEquals("HIGH", knowledgeList.get(0).getTrustLevel());
        assertEquals(result.getMetadata(),knowledgeList.get(0).getMetadata());
        assertEquals("hybrid", knowledgeList.get(0).getHitReason());
        assertEquals(0.91, knowledgeList.get(0).getScore());
        assertEquals(1.0, meterRegistry.get("agent.kb.retrieval.total")
                .tag("source", "knowledge_base")
                .tag("outcome", "hit")
                .counter()
                .count());
    }

    @Test
    void shouldReportUnavailableWithoutLocalFallback() throws Exception {
        KnowledgeBaseClient client = mock(KnowledgeBaseClient.class);
        when(client.isEnabled()).thenReturn(true);
        when(client.searchMedicalKnowledge("合成问题", 3, null, null, null, null)).thenThrow(new IOException("unavailable"));
        HealthKnowledgeService service = new HealthKnowledgeService(client, new AgentMetrics(new SimpleMeterRegistry()));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> service.searchByKeyword("合成问题", 3));
    }

    @Test
    void shouldKeepEmptyResultWithoutLocalFallback() throws Exception {
        KnowledgeBaseClient client = mock(KnowledgeBaseClient.class);
        when(client.isEnabled()).thenReturn(true);
        when(client.searchMedicalKnowledge("合成问题", 3, null, null, null, null)).thenReturn(List.of());
        HealthKnowledgeService service = new HealthKnowledgeService(client, new AgentMetrics(new SimpleMeterRegistry()));
        org.junit.jupiter.api.Assertions.assertTrue(service.getByTopic("合成问题", 3).isEmpty());
    }
}
