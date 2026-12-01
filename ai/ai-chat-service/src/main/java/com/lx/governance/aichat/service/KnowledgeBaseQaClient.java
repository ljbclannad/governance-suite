package com.lx.governance.aichat.service;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.lx.governance.aichat.dto.kb.KbApiResponse;
import com.lx.governance.aichat.dto.kb.KbSearchRequest;
import com.lx.governance.aichat.dto.kb.KbSearchResponse;
import com.lx.governance.aichat.dto.kb.KbSearchResult;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
public class KnowledgeBaseQaClient {

    private final RestClient restClient;
    private final boolean enabled;
    private final String kbId;

    public KnowledgeBaseQaClient(
            @Qualifier("knowledgeBaseRestClient") RestClient restClient,
            @Value("${ai-chat.kb.enabled:true}") boolean enabled,
            @Value("${ai-chat.kb.kb-id:}") String kbId) {
        this.restClient = restClient;
        this.enabled = enabled;
        this.kbId = kbId;
    }

    public boolean isEnabled() {
        return enabled && kbId != null && !kbId.isBlank();
    }

    public List<KbSearchResult> search(KbSearchRequest request) {
        if (!isEnabled()) throw new KnowledgeUnavailableException("NOT_CONFIGURED");
        try {
            KbApiResponse<KbSearchResponse> response = restClient.post()
                    .uri("/api/kb/{kbId}/search", kbId).body(request).retrieve()
                    .body(new ParameterizedTypeReference<KbApiResponse<KbSearchResponse>>() {});
            if (response == null || !response.isSuccess() || response.getData() == null)
                throw new KnowledgeUnavailableException("INVALID_RESPONSE");
            KbSearchResponse data = response.getData();
            if (!Boolean.TRUE.equals(data.getSuccess()) || data.getRetrievalStatus() == null
                    || !List.of("HIT", "EMPTY", "NO_PUBLISHED_EVIDENCE").contains(data.getRetrievalStatus())
                    || data.getResults() == null)
                throw new KnowledgeUnavailableException(data.getRetrievalStatus() == null ? "INVALID_RESPONSE" : data.getRetrievalStatus());
            return data.getResults();
        } catch (RestClientException e) {
            throw new KnowledgeUnavailableException("CONNECTION_OR_RESPONSE_ERROR");
        }
    }

    public static class KnowledgeUnavailableException extends RuntimeException {
        public KnowledgeUnavailableException(String status) { super(status); }
    }
}
