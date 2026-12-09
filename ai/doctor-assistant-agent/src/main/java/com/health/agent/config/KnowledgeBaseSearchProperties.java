package com.health.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Data
@ConfigurationProperties(prefix = "doctor.agent.knowledge-base")
public class KnowledgeBaseSearchProperties {
    private boolean enabled = true, useRewrite = true, rerank = true, hybridSearch = true;
    private String serviceToken, baseUrl = "http://localhost:8103", kbId = "medical-default",
            businessDomain = "medical", applicableScope = "doctor_assistant", trustLevel = "HIGH";
    private int topK = 3, connectTimeoutSeconds = 1, readTimeoutSeconds = 3, callTimeoutMillis = 2500;
    private double similarityThreshold = 0.2d;
}
