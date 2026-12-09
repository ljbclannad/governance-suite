package com.health.agent.vector;

import com.health.agent.metrics.VectorMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Slf4j
@Service
public class VectorSearchService {
    @Autowired
    private MilvusClient milvusClient;
    @Autowired
    private EmbeddingGenerator embeddingGenerator;
    @Autowired
    private VectorMetrics vectorMetrics;
    @Value("${vector.search.top-k:5}")
    private int defaultTopK;

    @Cacheable(value = "vectorSearch", key = "#query + '_' + #topK")
    public List<CaseVector> searchSimilarCases(String query, int topK) {
        long start = System.currentTimeMillis();
        log.info("搜索相似病例: query={}, topK={}", query, topK);
        vectorMetrics.recordSearchRequest(topK);
        if (!isAvailable()) {
            vectorMetrics.recordSearchFailure("VECTOR_NOT_READY", System.currentTimeMillis() - start);
            log.warn("向量检索未启用或仍处于 Mock Embedding 模式，已跳过真实检索");
            return Collections.emptyList();
        }
        try {
            List<CaseVector> results = milvusClient.search(embeddingGenerator.generateEmbedding(query), topK);
            long duration = System.currentTimeMillis() - start;
            vectorMetrics.recordSearchSuccess(results.size(), duration);
            log.info("找到相似病例: count={}, duration={}ms", results.size(), duration);
            return results;
        } catch (Exception e) {
            vectorMetrics.recordSearchFailure(e.getClass().getSimpleName(), System.currentTimeMillis() - start);
            log.error("向量检索失败", e);
            return Collections.emptyList();
        }
    }

    public List<CaseVector> searchSimilarCases(String query) {
        return searchSimilarCases(query, defaultTopK);
    }

    public void addCase(CaseVector caseVector) {
        long start = System.currentTimeMillis();
        log.info("添加病例向量: caseId={}", caseVector.getCaseId());
        requireAvailable();
        prepareEmbedding(caseVector);
        milvusClient.insert(caseVector);
        vectorMetrics.recordInsert(1, System.currentTimeMillis() - start);
    }

    public void batchAddCases(List<CaseVector> caseVectors) {
        long start = System.currentTimeMillis();
        log.info("批量添加病例向量: count={}", caseVectors.size());
        requireAvailable();
        caseVectors.forEach(this::prepareEmbedding);
        milvusClient.batchInsert(caseVectors);
        vectorMetrics.recordInsert(caseVectors.size(), System.currentTimeMillis() - start);
    }

    private void requireAvailable() {
        if (!isAvailable()) throw new IllegalStateException("VECTOR_NOT_READY: 当前未启用真实向量检索能力");
    }

    private void prepareEmbedding(CaseVector cv) {
        StringBuilder sb = new StringBuilder();
        appendField(sb, "病例描述", cv.getDescription());
        appendField(sb, "诊断结果", cv.getDiagnosis());
        appendList(sb, "症状", cv.getSymptoms());
        appendList(sb, "慢性病", cv.getChronicDiseases());
        appendList(sb, "处方药物", cv.getMedications());
        cv.setEmbedding(embeddingGenerator.generateEmbedding(sb.toString()));
        cv.setCreatedAt(LocalDateTime.now());
    }

    private static void appendField(StringBuilder sb, String label, String val) {
        if (val != null) sb.append(label).append(": ").append(val).append('\n');
    }

    private static void appendList(StringBuilder sb, String label, List<String> vals) {
        if (vals != null && !vals.isEmpty()) sb.append(label).append(": ").append(String.join(", ", vals)).append('\n');
    }

    public boolean isAvailable() {
        return milvusClient.isEnabled() && embeddingGenerator.isRealProviderConfigured();
    }
}
