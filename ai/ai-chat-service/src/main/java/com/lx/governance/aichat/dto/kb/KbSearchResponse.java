package com.lx.governance.aichat.dto.kb;

import java.util.List;

import lombok.Data;

@Data
public class KbSearchResponse {
    private Boolean success;
    private String retrievalStatus;
    private String backend;
    private String degradedReason;
    private List<KbSearchResult> results;
    private Integer totalCount;
}
