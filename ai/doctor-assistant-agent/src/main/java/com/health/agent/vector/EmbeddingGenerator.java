package com.health.agent.vector;

import com.health.agent.metrics.VectorMetrics;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

@Slf4j
@Component
public class EmbeddingGenerator {
    @Autowired
    private VectorMetrics vectorMetrics;
    @Value("${milvus.dimension:768}")
    private int dimension;
    @Value("${embedding.use-mock:true}")
    private boolean useMock;

    @PostConstruct
    void logMode() {
        if (useMock) log.warn("EmbeddingGenerator 当前运行在 MOCK 模式，向量检索结果仅适用于本地联调和测试");
        else log.info("EmbeddingGenerator 已切换到 REAL 模式，要求接入真实 Embedding Provider");
    }

    public List<Float> generateEmbedding(String text) {
        long start = System.currentTimeMillis();
        String safe = Objects.requireNonNull(text, "embedding text must not be null");
        if (!useMock) {
            throw new IllegalStateException("REAL_EMBEDDING_NOT_IMPLEMENTED: embedding.use-mock=false, 但当前项目尚未接入真实 Embedding Provider");
        }
        List<Float> embedding = generateMockEmbedding(safe);
        vectorMetrics.recordEmbeddingGeneration(System.currentTimeMillis() - start, true);
        return embedding;
    }

    private List<Float> generateMockEmbedding(String text) {
        Random textRandom = new Random(text.hashCode());
        List<Float> raw = new ArrayList<>(dimension);
        float normSq = 0;
        for (int i = 0; i < dimension; i++) {
            float v = textRandom.nextFloat() * 2 - 1;
            raw.add(v);
            normSq += v * v;
        }
        float norm = (float) Math.sqrt(normSq);
        List<Float> normalized = new ArrayList<>(dimension);
        for (float v : raw) normalized.add(v / norm);
        log.debug("生成 Mock Embedding: textLength={}, dimension={}", text.length(), dimension);
        return normalized;
    }

    public List<List<Float>> batchGenerateEmbedding(List<String> texts) {
        return texts.stream().map(this::generateEmbedding).toList();
    }

    public boolean isMockMode() { return useMock; }
    public boolean isRealProviderConfigured() { return !useMock; }
}
