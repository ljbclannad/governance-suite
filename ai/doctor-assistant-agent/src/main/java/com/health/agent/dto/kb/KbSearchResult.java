package com.health.agent.dto.kb;

import lombok.Data;

import java.util.Map;

@Data
public class KbSearchResult {
    private String chunkId, docId, title, tags, businessDomain, source, applicableScope, trustLevel, content, hitReason;
    private Double score;
    private Map<String, Object> metadata;
}
