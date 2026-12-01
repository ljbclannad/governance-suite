package com.lx.governance.knowledgebase.ragflow;

import java.time.Duration;
import lombok.Data;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.AssertTrue;
import org.springframework.validation.annotation.Validated;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Validated
@Component
@ConfigurationProperties(prefix = "knowledge-base.ragflow")
public class RagflowProperties {
    private String baseUrl = "http://localhost:9380";
    private String apiKey = "";
    private String embeddingModel = "";
    private String rerankModel = "";
    private String parserConfigJson = "{}";
    private Duration connectTimeout = Duration.ofMillis(500);
    private Duration searchTimeout = Duration.ofMillis(2000);
    private Duration syncTimeout = Duration.ofSeconds(30);
    private Duration parseTimeout = Duration.ofHours(2);
    @Min(1)
    private int maxAttempts = 3;
    @Min(1)
    private int maxPages = 1000;
    @Min(1)
    @Max(100)
    private int candidateCount = 50;
    @Min(1)
    private int knnTopK = 1024;
    @Min(1)
    private int knnNumCandidates = 2048;
    @DecimalMin("0")
    @DecimalMax("1")
    private double keywordsWeight = 0.7;
    @DecimalMin("0")
    @DecimalMax("1")
    private double similarityThreshold = 0.2;
    @Min(1)
    private int maxContextCharacters = 6000;
    private boolean workerEnabled = true;
    @AssertTrue(message = "RAGFlow 的候选数量与超时配置无效")
    public boolean isBudgetValid() {
        return knnNumCandidates >= knnTopK && knnTopK >= candidateCount
                && connectTimeout != null && !connectTimeout.isNegative() && !connectTimeout.isZero()
                && searchTimeout != null && !searchTimeout.isNegative() && !searchTimeout.isZero()
                && syncTimeout != null && !syncTimeout.isNegative() && !syncTimeout.isZero()
                && parseTimeout != null && !parseTimeout.isNegative() && !parseTimeout.isZero();
    }
}
