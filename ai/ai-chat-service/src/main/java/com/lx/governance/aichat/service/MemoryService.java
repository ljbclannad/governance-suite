package com.lx.governance.aichat.service;

import com.lx.governance.aichat.client.VectorMemoryClientFixed;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {
    private final VectorMemoryClientFixed vectorMemoryClient;
    private final ContextBudgetProperties properties;

    public List<MemoryItemDTO> retrieveMemories(String groupId, String customerId, String query) {
        return retrieveMemories(groupId, customerId, query, null, null, null, null, null);
    }

    public List<MemoryItemDTO> retrieveMemories(String groupId, String customerId, StructuredMemoryQuery sq) {
        var f = sq != null ? sq.getFilter() : null;
        return retrieveMemories(groupId, customerId, sq != null ? sq.getSemanticQuery() : "",
                f != null ? f.getMemoryTypes() : null, f != null ? f.getMinConfidence() : null,
                f != null ? f.getVerifiedOnly() : null, f != null ? f.getRecentDays() : null, sq);
    }

    public List<MemoryItemDTO> retrieveMemories(String groupId, String customerId, String query,
            Set<String> memoryTypes, Double minConfidence, Boolean verifiedOnly, Integer recentDays) {
        return retrieveMemories(groupId, customerId, query, memoryTypes, minConfidence, verifiedOnly, recentDays, null);
    }

    private List<MemoryItemDTO> retrieveMemories(String groupId, String customerId, String query,
            Set<String> memoryTypes, Double minConfidence, Boolean verifiedOnly, Integer recentDays,
            StructuredMemoryQuery structuredQuery) {
        StructuredMemoryQuery effective = structuredQuery != null ? structuredQuery : StructuredMemoryQuery.builder()
                .originalMessage(query).semanticQuery(query)
                .filter(StructuredMemoryQuery.MemoryFilter.builder().memoryTypes(memoryTypes)
                        .minConfidence(minConfidence).verifiedOnly(verifiedOnly).recentDays(recentDays).build())
                .planSource("LEGACY").planReason("compatibility_bridge").build();
        int maxCount = properties.getMemory().getMaxCount();
        double threshold = properties.getMemory().getSimilarityThreshold();
        log.info("开始分层检索记忆 - groupId: {}, customerId: {}, maxCount: {}, threshold: {}", groupId, customerId, maxCount, threshold);
        try {
            List<MemoryItemDTO> memories = vectorMemoryClient.requestMemories(groupId, customerId, query,
                    maxCount * 2, memoryTypes, minConfidence, verifiedOnly, recentDays, effective);
            log.info("向量检索返回 {} 条记忆", memories.size());
            List<MemoryItemDTO> filtered = memories.stream()
                    .filter(m -> m.getSimilarity() != null && m.getSimilarity() >= threshold).toList();
            log.info("相似度过滤后剩余 {} 条记忆", filtered.size());
            if (properties.getMemory().isEnableDeduplication()) {
                filtered = deduplicateMemories(filtered);
                log.info("去重后剩余 {} 条记忆", filtered.size());
            }
            List<MemoryItemDTO> result = filtered.stream()
                    .sorted(Comparator.comparing(MemoryItemDTO::getSimilarity).reversed()).limit(maxCount).toList();
            log.info("最终返回 {} 条记忆", result.size());
            return result;
        } catch (Exception ex) {
            log.error("记忆检索失败 - groupId: {}, customerId: {}", groupId, customerId, ex);
            return new ArrayList<>();
        }
    }

    private List<MemoryItemDTO> deduplicateMemories(List<MemoryItemDTO> memories) {
        if (memories.isEmpty()) return memories;
        List<MemoryItemDTO> deduplicated = new ArrayList<>();
        for (MemoryItemDTO memory : memories) {
            boolean duplicate = false;
            for (MemoryItemDTO existing : deduplicated) {
                if (isSimilarContent(memory.getContent(), existing.getContent())) {
                    duplicate = true;
                    if (memory.getSimilarity() > existing.getSimilarity()) {
                        deduplicated.remove(existing);
                        deduplicated.add(memory);
                    }
                    break;
                }
            }
            if (!duplicate) deduplicated.add(memory);
        }
        return deduplicated;
    }

    private boolean isSimilarContent(String c1, String c2) {
        if (c1 == null || c2 == null) return false;
        if (c1.equals(c2)) return true;
        int maxLen = Math.max(c1.length(), c2.length());
        return (maxLen - Math.min(c1.length(), c2.length())) * 1.0 / maxLen <= 0.2
                && (c1.contains(c2) || c2.contains(c1));
    }

    public void extractMemory(String groupId, String customerId, String userMessage, String aiResponse) {
        vectorMemoryClient.triggerMemoryExtraction(groupId, customerId, userMessage, aiResponse);
    }
}
