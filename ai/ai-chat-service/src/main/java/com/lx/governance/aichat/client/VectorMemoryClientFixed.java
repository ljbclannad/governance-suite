package com.lx.governance.aichat.client;

import com.lx.governance.aichat.dto.ExtractionRequestMessage;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.MemoryRequestMessage;
import com.lx.governance.aichat.dto.MemoryResponseMessage;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import com.lx.governance.common.trace.Trace;
import java.util.List;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Slf4j
@Component
public class VectorMemoryClientFixed {
    private static final String EXTRACTION_QUEUE = "memory.extraction.queue";
    private final RabbitTemplate rabbitTemplate;
    private final RestClient restClient;

    public VectorMemoryClientFixed(RabbitTemplate rabbitTemplate,
            @Qualifier("vectorMemoryRestClient") RestClient restClient) {
        this.rabbitTemplate = rabbitTemplate;
        this.restClient = restClient;
    }

    public List<MemoryItemDTO> requestMemories(String groupId, String customerId, String query, Integer topK) {
        return requestMemories(groupId, customerId, query, topK, null, null, null, null, null);
    }

    public List<MemoryItemDTO> requestMemories(String groupId, String customerId, String query, Integer topK,
            Set<String> memoryTypes, Double minConfidence, Boolean verifiedOnly, Integer recentDays,
            StructuredMemoryQuery structuredQuery) {
        String correlationId = Trace.getOrCreate();
        MemoryRequestMessage req = new MemoryRequestMessage();
        req.setGroupId(groupId);
        req.setCustomerId(customerId);
        req.setQuery(query);
        req.setTopK(topK != null ? topK : 5);
        req.setCorrelationId(correlationId);
        req.setTimestamp(System.currentTimeMillis());
        req.setMemoryTypes(memoryTypes);
        req.setMinConfidence(minConfidence);
        req.setVerifiedOnly(verifiedOnly);
        req.setRecentDays(recentDays);
        req.setStructuredQuery(structuredQuery);
        MemoryResponseMessage response = restClient.post().uri("/internal/memories/search")
                .header("X-Correlation-Id", correlationId).body(req).retrieve().body(MemoryResponseMessage.class);
        if (response == null || !Boolean.TRUE.equals(response.getSuccess()) || response.getData() == null) {
            throw new IllegalStateException("记忆服务未返回有效结果");
        }
        return response.getData();
    }

    public void triggerMemoryExtraction(String groupId, String customerId, String userMessage, String aiResponse) {
        String correlationId = Trace.getOrCreate();
        log.info("Triggering memory extraction: groupId={}, customerId={}, correlationId={}", groupId, customerId, correlationId);
        ExtractionRequestMessage req = new ExtractionRequestMessage();
        req.setGroupId(groupId);
        req.setCustomerId(customerId);
        req.setUserMessage(userMessage);
        req.setAiResponse(aiResponse);
        req.setCorrelationId(correlationId);
        req.setTimestamp(System.currentTimeMillis());
        rabbitTemplate.convertAndSend(EXTRACTION_QUEUE, req);
        log.info("Memory extraction request sent: groupId={}, customerId={}, correlationId={}", groupId, customerId, correlationId);
    }
}
