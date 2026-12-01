package com.health.agent.client;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.health.agent.config.KnowledgeBaseSearchProperties;
import com.health.agent.dto.kb.KbApiResponse;
import com.health.agent.dto.kb.KbSearchRequest;
import com.health.agent.dto.kb.KbSearchResponse;
import com.health.agent.dto.kb.KbSearchResult;

import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

@Slf4j
@Component
public class KnowledgeBaseClient {

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");

    private final KnowledgeBaseSearchProperties properties;
    private final ObjectMapper objectMapper;
    private final OkHttpClient client;

    public KnowledgeBaseClient(KnowledgeBaseSearchProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.client = new OkHttpClient.Builder()
                .connectTimeout(properties.getConnectTimeoutSeconds(), TimeUnit.SECONDS)
                .readTimeout(properties.getReadTimeoutSeconds(), TimeUnit.SECONDS)
                .callTimeout(properties.getCallTimeoutMillis(), TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build();
    }

    public boolean isEnabled() {
        return properties.isEnabled()
                && properties.getBaseUrl() != null
                && !properties.getBaseUrl().isBlank()
                && properties.getKbId() != null
                && !properties.getKbId().isBlank();
    }

    public List<KbSearchResult> searchMedicalKnowledge(String query, int topK) throws IOException {
        return searchMedicalKnowledge(query, topK, null, null, null, null);
    }

    public List<KbSearchResult> searchMedicalKnowledge(
            String query,
            int topK,
            String retrievalProfile,
            String applicableScope,
            String trustLevel,
            List<String> sourceTypes) throws IOException {
        if (!isEnabled()) {
            throw new IOException("knowledge-base-service NOT_CONFIGURED");
        }

        KbSearchRequest request = new KbSearchRequest();
        request.setQuery(query);
        request.setTopK(Math.max(1, Math.min(topK, properties.getTopK())));
        request.setSimilarityThreshold(properties.getSimilarityThreshold());
        request.setUseRewrite(properties.isUseRewrite());
        request.setRerank(properties.isRerank());
        request.setHybridSearch(properties.isHybridSearch());
        request.setBusinessDomain(properties.getBusinessDomain());
        request.setRetrievalProfile(retrievalProfile);
        request.setApplicableScope(applicableScope != null && !applicableScope.isBlank()
                ? applicableScope
                : properties.getApplicableScope());
        request.setTrustLevel(trustLevel != null && !trustLevel.isBlank()
                ? trustLevel
                : properties.getTrustLevel());
        request.setSourceTypes(sourceTypes);

        String url = properties.getBaseUrl() + "/api/kb/" + properties.getKbId() + "/search";
        String body = objectMapper.writeValueAsString(request);
        Request.Builder httpRequestBuilder = new Request.Builder()
                .url(url)
                .post(RequestBody.create(body, JSON));
        if (properties.getServiceToken() != null && !properties.getServiceToken().isBlank()) {
            httpRequestBuilder.header("X-KB-Service-Token", properties.getServiceToken());
        }
        Request httpRequest = httpRequestBuilder.build();

        try (Response response = client.newCall(httpRequest).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("knowledge-base-service HTTP " + response.code());
            }
            String responseBody = response.body().string();
            KbApiResponse<KbSearchResponse> apiResponse = objectMapper.readValue(
                    responseBody,
                    new TypeReference<KbApiResponse<KbSearchResponse>>() {
                    });
            if (apiResponse == null || !apiResponse.isSuccess() || apiResponse.getData() == null) {
                throw new IOException("knowledge-base-service INVALID_RESPONSE");
            }
            KbSearchResponse data = apiResponse.getData();
            if (!Boolean.TRUE.equals(data.getSuccess()) || data.getRetrievalStatus() == null
                    || !List.of("HIT", "EMPTY", "NO_PUBLISHED_EVIDENCE").contains(data.getRetrievalStatus())
                    || data.getResults() == null)
                throw new IOException("knowledge-base-service retrieval unavailable: " + data.getRetrievalStatus());
            return data.getResults();
        } catch (IOException e) {
            log.warn("调用 knowledge-base-service 失败: errorType={}", e.getClass().getSimpleName());
            throw e;
        }
    }
}
