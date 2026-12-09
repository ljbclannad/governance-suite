package com.health.agent.dto.kb;

import lombok.Data;

import java.util.List;

@Data
public class KbSearchResponse {
    private Boolean success;
    private String retrievalStatus, backend, degradedReason;
    private List<KbSearchResult> results;
    private Integer totalCount;
}
