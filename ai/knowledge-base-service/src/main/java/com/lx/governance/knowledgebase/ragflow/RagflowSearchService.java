package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.lx.governance.knowledgebase.dto.SearchRequest;
import com.lx.governance.knowledgebase.dto.SearchResponse;
import com.lx.governance.knowledgebase.dto.SearchResult;
import com.lx.governance.knowledgebase.entity.KnowledgeBase;
import com.lx.governance.knowledgebase.entity.KnowledgeDocument;
import com.lx.governance.knowledgebase.entity.KnowledgeDocumentChunk;
import com.lx.governance.knowledgebase.service.MedicalQueryUnderstandingService;
import com.lx.governance.knowledgebase.service.MedicalRetrievalAuditService;
import com.lx.governance.knowledgebase.service.MedicalRetrievalProfileService;
import com.lx.governance.knowledgebase.service.MedicalSearchRerankService;
import com.lx.governance.knowledgebase.service.MedicalSearchTermNormalizer;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class RagflowSearchService {
    private final RagflowStore store;
    private final RagflowClient client;
    private final RagflowProperties properties;
    private final MedicalRetrievalProfileService profiles;
    private final MedicalSearchTermNormalizer terms;
    private final MedicalQueryUnderstandingService queries;
    private final MedicalSearchRerankService rules;
    private final MedicalRetrievalAuditService audit;
    private final MeterRegistry metrics;

    public SearchResponse search(String kbId, SearchRequest original) {
        long started = System.nanoTime();
        SearchResponse response;
        try { response = retrieve(kbId, original); }
        catch (RagflowException e) {
            response = status("UNAVAILABLE", e.code());
            log.warn("RAGFlow 检索不可用: kbId={}, code={}", kbId, e.code());
        } catch (Exception e) {
            response = status("UNAVAILABLE", "LOCAL_VALIDATION_UNAVAILABLE");
            log.error("知识证据校验失败: kbId={}, errorType={}", kbId, e.getClass().getSimpleName());
        }
        metrics.counter("kb.ragflow.search.total", "status", response.getRetrievalStatus()).increment();
        metrics.timer("kb.ragflow.search.duration", "status", response.getRetrievalStatus())
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        audit.recordSearch(kbId, original, response.getResults(), null, false, response.getDegradedReason());
        return response;
    }

    private SearchResponse retrieve(String kbId, SearchRequest original) {
        KnowledgeBase kb = store.kb(kbId);
        if (kb == null || !"ACTIVE".equals(kb.getStatus())) return status("NOT_FOUND", null);
        if (!"READY".equals(kb.getSyncStatus()) || kb.getDatasetId() == null) return status("NOT_READY", kb.getSyncError());
        SearchRequest request = profiles.applyProfile(original);
        String query = terms.expandQuery(request.getQuery());
        if (Boolean.TRUE.equals(request.getUseRewrite())) query = queries.understand(query).getRewrittenQuery();
        List<KnowledgeDocument> published = store.documents(kbId).stream().filter(RagflowSearchService::published).toList();
        if (published.isEmpty()) return status("NO_PUBLISHED_EVIDENCE", null);
        List<String> remoteDocs = published.stream().filter(d -> matches(request, d))
                .map(KnowledgeDocument::getRemoteDocumentId).filter(Objects::nonNull).toList();
        if (remoteDocs.isEmpty()) return status("EMPTY", null); // 空白名单绝不能传给远端变成全库搜索。
        if (Boolean.TRUE.equals(request.getRerank()) && properties.getRerankModel().isBlank())
            throw new RagflowException("RERANK_NOT_CONFIGURED", false);
        int candidates = Math.min(100, Math.max(request.getTopK(), properties.getCandidateCount()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question", query);
        body.put("dataset_ids", List.of(kb.getDatasetId()));
        body.put("document_ids", remoteDocs);
        body.put("page", 1);
        body.put("page_size", candidates);
        body.put("knn_top_k", properties.getKnnTopK());
        body.put("knn_num_candidates", properties.getKnnNumCandidates());
        body.put("rerank_candidates_count", candidates);
        body.put("keywords_similarity_weight", Boolean.TRUE.equals(request.getHybridSearch()) ? properties.getKeywordsWeight() : 0.0);
        body.put("similarity_threshold", request.getSimilarityThreshold() == null ? properties.getSimilarityThreshold() : request.getSimilarityThreshold());
        body.put("rerank_id", Boolean.TRUE.equals(request.getRerank()) ? properties.getRerankModel() : "");
        body.put("highlight", false);
        body.put("use_kg", false);
        body.put("include_knowledge_compilation", false);
        List<JsonNode> remote = client.retrieve(body);
        if (remote.size() > candidates) throw new RagflowException("EXCESSIVE_RETRIEVAL_RESPONSE", false);
        // HTTP 返回后再读当前状态，拒绝请求在途期间已撤销的文档。
        KnowledgeBase currentKb = store.kb(kbId);
        if (currentKb == null || !"ACTIVE".equals(currentKb.getStatus())) return status("NOT_FOUND", null);
        Map<String, KnowledgeDocument> current = store.documents(kbId).stream().filter(RagflowSearchService::published)
                .filter(d -> matches(request, d) && remoteDocs.contains(d.getRemoteDocumentId()))
                .collect(Collectors.toMap(KnowledgeDocument::getRemoteDocumentId, d -> d));
        List<String> ids = remote.stream().map(c -> c.path("id").asText()).filter(s -> !s.isBlank()).toList();
        Map<String, KnowledgeDocumentChunk> snapshots = store.searchChunks(kbId, ids).stream()
                .collect(Collectors.toMap(c -> c.getDocId() + ":" + c.getRemoteChunkId(), c -> c));
        List<SearchResult> results = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        for (JsonNode chunk : remote) {
            KnowledgeDocument doc = current.get(chunk.path("document_id").asText());
            if (doc == null || !kb.getDatasetId().equals(chunk.path("dataset_id").asText())) continue;
            KnowledgeDocumentChunk snapshot = snapshots.get(doc.getDocId() + ":" + chunk.path("id").asText());
            if (snapshot == null || !Objects.equals(doc.getRevision(), snapshot.getIndexRevision())
                    || !snapshot.getContent().equals(chunk.path("content").asText()) || !used.add(snapshot.getChunkId())) continue;
            if (!chunk.path("similarity").isNumber() || !Double.isFinite(chunk.path("similarity").asDouble())) continue;
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sourceMetadata", SourceMetadata.evidence(doc));
            metadata.put("indexRevision", snapshot.getIndexRevision());
            metadata.put("positions", snapshot.getPositions());
            metadata.put("retrievalScore", chunk.path("similarity").asDouble());
            metadata.put("scoreType", Boolean.TRUE.equals(request.getRerank()) ? "ragflow_reranked_with_medical_rules" : "ragflow_hybrid_with_medical_rules");
            results.add(SearchResult.builder().chunkId(snapshot.getChunkId()).docId(doc.getDocId()).title(doc.getTitle())
                    .tags(doc.getTags()).businessDomain(doc.getBusinessDomain()).source(doc.getSource())
                    .applicableScope(doc.getApplicableScope()).trustLevel(doc.getTrustLevel()).content(snapshot.getContent())
                    .score(chunk.path("similarity").asDouble()).metadata(metadata).hitReason("ragflow").build());
        }
        metrics.counter("kb.ragflow.filtered.total").increment(remote.size() - results.size());
        List<SearchResult> ranked = rules.rerank(request, results, results.size());
        if (Boolean.TRUE.equals(request.getDiversifyDocuments())) {
            List<SearchResult> diverse = new ArrayList<>();
            Set<String> seenDocuments = new LinkedHashSet<>();
            for (SearchResult result : ranked) if (seenDocuments.add(result.getDocId())) diverse.add(result);
            for (SearchResult result : ranked) if (!diverse.contains(result)) diverse.add(result);
            ranked = diverse;
        }
        int remaining = properties.getMaxContextCharacters();
        List<SearchResult> bounded = new ArrayList<>();
        for (SearchResult result : ranked) {
            if (remaining <= 0 || bounded.size() >= request.getTopK()) break;
            if (result.getContent().length() > remaining) {
                metrics.counter("kb.ragflow.context.skipped", "reason", "whole_chunk_budget").increment();
                continue; // 不切断条件、否定词、表格单位或脚注，继续尝试后续完整候选。
            }
            remaining -= result.getContent().length();
            bounded.add(result);
        }
        return SearchResponse.builder().success(true).backend("ragflow").retrievalStatus(bounded.isEmpty() ? "EMPTY" : "HIT")
                .degradedReason(!ranked.isEmpty() && bounded.isEmpty() ? "EVIDENCE_EXCEEDS_CONTEXT_BUDGET" : null)
                .results(bounded).totalCount(bounded.size()).build();
    }

    static boolean published(KnowledgeDocument doc) {
        if (!Boolean.TRUE.equals(doc.getIsActive()) || Boolean.TRUE.equals(doc.getIsArchived()) || Boolean.TRUE.equals(doc.getInvalidated())
                || !"ACTIVE".equals(doc.getStatus()) || !"approved".equals(doc.getReviewStatus())
                || doc.getRevision() == null || !doc.getRevision().equals(doc.getIndexRevision())) return false;
        String expiry = RagflowStore.tags(doc.getTags()).get("expires_at");
        try {
            return expiry == null || (expiry.length() == 10 ? LocalDate.parse(expiry).isAfter(LocalDate.now())
                    : LocalDateTime.parse(expiry).isAfter(LocalDateTime.now()));
        } catch (RuntimeException e) { return false; }
    }

    static boolean matches(SearchRequest request, KnowledgeDocument doc) {
        Map<String, Object> metadata = SourceMetadata.parse(doc.getSourceMetadata());
        if (!equalOrBlank(request.getPublisher(), (String) metadata.get("publisher"))
                || !equalOrBlank(request.getSection(), (String) metadata.get("section"))) return false;
        if (request.getContentTypes() != null && !request.getContentTypes().contains(metadata.get("contentType"))) return false;
        if (request.getDocIds() != null && !request.getDocIds().contains(doc.getDocId())) return false;
        if (request.getTitleKeyword() != null && !doc.getTitle().contains(request.getTitleKeyword())) return false;
        if (!equalOrBlank(request.getBusinessDomain(), doc.getBusinessDomain()) || !equalOrBlank(request.getSource(), doc.getSource())) return false;
        if (request.getApplicableScope() != null && !request.getApplicableScope().isBlank()
                && !Arrays.asList(doc.getApplicableScope().split(",")).contains(request.getApplicableScope())) return false;
        if (request.getTrustLevel() != null && trust(doc.getTrustLevel()) < trust(request.getTrustLevel())) return false;
        Set<String> tags = Arrays.stream(doc.getTags().split(",")).map(String::trim).collect(Collectors.toSet());
        Map<String, List<String>> groups = new HashMap<>();
        if (request.getTags() != null) for (String tag : request.getTags()) {
            if (tag == null || tag.isBlank()) continue;
            int colon = tag.indexOf(':');
            String key = colon > 0 ? tag.substring(0, colon) : tag;
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(tag);
        }
        if (groups.values().stream().anyMatch(group -> group.stream().noneMatch(tags::contains))) return false;
        if (request.getPublishDateFrom() != null && !request.getPublishDateFrom().isBlank()) {
            try {
                String date = RagflowStore.tags(doc.getTags()).get("publish_date");
                if (date == null || LocalDate.parse(date).isBefore(LocalDate.parse(request.getPublishDateFrom()))) return false;
            } catch (RuntimeException e) { return false; }
        }
        return true;
    }
    private static boolean equalOrBlank(String filter, String value) { return filter == null || filter.isBlank() || filter.equals(value); }
    private static int trust(String value) { return "HIGH".equals(value) ? 3 : "MEDIUM".equals(value) ? 2 : "LOW".equals(value) ? 1 : 0; }
    private static SearchResponse status(String status, String reason) {
        return SearchResponse.builder().success(List.of("HIT", "EMPTY", "NO_PUBLISHED_EVIDENCE").contains(status))
                .backend("ragflow").retrievalStatus(status).degradedReason(reason).results(List.of()).totalCount(0).build();
    }
}
