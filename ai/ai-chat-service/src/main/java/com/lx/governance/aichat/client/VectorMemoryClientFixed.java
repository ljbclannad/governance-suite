package com.lx.governance.aichat.client;

import com.lx.governance.aichat.dto.ExtractionRequestMessage;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.MemoryRequestMessage;
import com.lx.governance.aichat.dto.MemoryResponseMessage;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import com.lx.governance.common.trace.Trace;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Set;

/**
 * 向量记忆客户端：同步 HTTP 检索，MQ 异步提取
 */
@Slf4j
@Component
public class VectorMemoryClientFixed {

    private final RabbitTemplate rabbitTemplate;
    private final RestClient restClient;

    public VectorMemoryClientFixed(RabbitTemplate rabbitTemplate,
            @Qualifier("vectorMemoryRestClient") RestClient restClient) {
        this.rabbitTemplate = rabbitTemplate;
        this.restClient = restClient;
    }

    private static final String EXTRACTION_QUEUE = "memory.extraction.queue";

    public List<MemoryItemDTO> requestMemories(String groupId, String customerId, String query, Integer topK) {
        return requestMemories(groupId, customerId, query, topK, null, null, null, null, null);
    }

    public List<MemoryItemDTO> requestMemories(
            String groupId,
            String customerId,
            String query,
            Integer topK,
            Set<String> memoryTypes,
            Double minConfidence,
            Boolean verifiedOnly,
            Integer recentDays,
            StructuredMemoryQuery structuredQuery) {
        String correlationId = Trace.getOrCreate();

        MemoryRequestMessage request = new MemoryRequestMessage();
        request.setGroupId(groupId);
        request.setCustomerId(customerId);
        request.setQuery(query);
        request.setTopK(topK != null ? topK : 5);
        request.setCorrelationId(correlationId);
        request.setTimestamp(System.currentTimeMillis());
        request.setMemoryTypes(memoryTypes);
        request.setMinConfidence(minConfidence);
        request.setVerifiedOnly(verifiedOnly);
        request.setRecentDays(recentDays);
        request.setStructuredQuery(structuredQuery);

        MemoryResponseMessage response = restClient.post()
                .uri("/internal/memories/search")
                .header("X-Correlation-Id", correlationId)
                .body(request).retrieve().body(MemoryResponseMessage.class);
        if (response == null || !Boolean.TRUE.equals(response.getSuccess()) || response.getData() == null) {
            throw new IllegalStateException("记忆服务未返回有效结果");
        }
        return response.getData();
    }

    /**
     * 触发记忆提取（异步，不等待响应）
     */
    public void triggerMemoryExtraction(String groupId, String customerId, String userMessage, String aiResponse) {
        String correlationId = Trace.getOrCreate();

        log.info("Triggering memory extraction: groupId={}, customerId={}, correlationId={}",
                groupId, customerId, correlationId);

        ExtractionRequestMessage request = new ExtractionRequestMessage();
        request.setGroupId(groupId);
        request.setCustomerId(customerId);
        request.setUserMessage(userMessage);
        request.setAiResponse(aiResponse);
        request.setCorrelationId(correlationId);
        request.setTimestamp(System.currentTimeMillis());

        // 异步发送，不等待响应
        rabbitTemplate.convertAndSend(EXTRACTION_QUEUE, request);

        log.info("Memory extraction request sent: groupId={}, customerId={}, correlationId={}",
                groupId, customerId, correlationId);
    }

}
