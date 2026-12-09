package com.health.agent.dto.kb;

import lombok.Data;

import java.util.List;

@Data
public class KbSearchRequest {
    private String query, retrievalProfile, businessDomain, applicableScope, trustLevel;
    private Integer topK;
    private Double similarityThreshold;
    private Boolean rerank, hybridSearch, useRewrite;
    private List<String> sourceTypes;
}
