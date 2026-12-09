package com.lx.governance.aichat.dto;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class RetrievalQuery {
    private String originalMessage, rewrittenQuery, rewriteSource, rewriteReason;
    @Builder.Default private List<String> keywords = new ArrayList<>();
    @Builder.Default private Set<String> suggestedMemoryTypes = new LinkedHashSet<>();
    private Double suggestedMinConfidence;
    private Boolean suggestedVerifiedOnly, contextDependent;
    private Integer suggestedRecentDays;
    private StructuredMemoryQuery structuredQuery;
}
