package com.lx.governance.vectormemory.application.retrieval;

import java.util.List;
import org.springframework.stereotype.Service;
import com.lx.governance.vectormemory.dto.MemoryItemDTO;
import com.lx.governance.vectormemory.dto.MemoryRequestMessage;
import com.lx.governance.vectormemory.dto.MemorySearchFilter;
import com.lx.governance.vectormemory.dto.StructuredMemoryQuery;
import com.lx.governance.vectormemory.domain.retrieval.StructuredMemoryQueryCompiler;
import lombok.RequiredArgsConstructor;

/** 统一 HTTP 与兼容 MQ 入口的检索校验及结构化过滤语义。 */
@Service
@RequiredArgsConstructor
public class MemoryQueryService {
    private final MemoryRetrievalService memoryRetrievalService;
    private final StructuredMemoryQueryCompiler structuredMemoryQueryCompiler;

    public List<MemoryItemDTO> query(MemoryRequestMessage request) {
        // 参数校验
        if (request.getGroupId() == null || request.getGroupId().isBlank()
                || request.getCustomerId() == null || request.getCustomerId().isBlank()
                || request.getQuery() == null) {
            throw new IllegalArgumentException("groupId, customerId, and query are required");
        }

        int topK = request.getTopK() != null ? request.getTopK() : 5;
        if (topK <= 0 || topK > 20) {
            throw new IllegalArgumentException("topK must be between 1 and 20");
        }

        StructuredMemoryQuery.MemoryFilter filter = request.getStructuredQuery() != null
                ? request.getStructuredQuery().getFilter()
                : null;
        MemorySearchFilter compiledFilter =
                structuredMemoryQueryCompiler.compile(
                        request.getStructuredQuery(),
                        MemorySearchFilter.builder()
                                .memoryTypes(filter != null ? filter.getMemoryTypes() : request.getMemoryTypes())
                                .minConfidence(filter != null ? filter.getMinConfidence() : request.getMinConfidence())
                                .verifiedOnly(filter != null ? filter.getVerifiedOnly() : request.getVerifiedOnly())
                                .recentDays(filter != null ? filter.getRecentDays() : request.getRecentDays())
                                .build());
        String effectiveQuery = request.getStructuredQuery() != null
                && request.getStructuredQuery().getSemanticQuery() != null
                && !request.getStructuredQuery().getSemanticQuery().isBlank()
                ? request.getStructuredQuery().getSemanticQuery()
                : request.getQuery();

        // 调用记忆检索服务
        List<MemoryItemDTO> memories = memoryRetrievalService.retrieveGroupMemories(
                effectiveQuery,
                request.getGroupId(),
                request.getCustomerId(),
                topK,
                compiledFilter.getMemoryTypes(),
                compiledFilter.getMinConfidence(),
                Boolean.TRUE.equals(compiledFilter.getVerifiedOnly()),
                compiledFilter.getRecentDays()
        );
        return memories;
    }
}
