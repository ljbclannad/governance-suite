package com.lx.governance.knowledgebase.controller;

import com.lx.governance.common.api.ApiResponse;
import com.lx.governance.knowledgebase.dto.SearchRequest;
import com.lx.governance.knowledgebase.dto.SearchResponse;
import com.lx.governance.knowledgebase.ragflow.RagflowSearchService;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/kb/{kbId}/search")
@RequiredArgsConstructor
public class SearchController {
    private final RagflowSearchService searchService;
    @PostMapping
    public ApiResponse<SearchResponse> search(@PathVariable String kbId, @Validated @RequestBody SearchRequest request) {
        return ApiResponse.ok(searchService.search(kbId, request), null);
    }
}
