package com.health.agent.client;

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
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class KnowledgeBaseClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final TypeReference<KbApiResponse<KbSearchResponse>> RESP_TYPE = new TypeReference<>() {};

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
                .retryOnConnectionFailure(false).build();
    }

    public boolean isEnabled() {
        return properties.isEnabled() && hasText(properties.getBaseUrl()) && hasText(properties.getKbId());
    }

    public List<KbSearchResult> searchMedicalKnowledge(String query, int topK) throws IOException {
        return searchMedicalKnowledge(query, topK, null, null, null, null);
    }

    public List<KbSearchResult> searchMedicalKnowledge(
            String query, int topK, String retrievalProfile, String applicableScope,
            String trustLevel, List<String> sourceTypes) throws IOException {
        if (!isEnabled()) throw new IOException("knowledge-base-service NOT_CONFIGURED");
        KbSearchRequest req = new KbSearchRequest();
        req.setQuery(query);
        req.setTopK(Math.max(1, Math.min(topK, properties.getTopK())));
        req.setSimilarityThreshold(properties.getSimilarityThreshold());
        req.setUseRewrite(properties.isUseRewrite());
        req.setRerank(properties.isRerank());
        req.setHybridSearch(properties.isHybridSearch());
        req.setBusinessDomain(properties.getBusinessDomain());
        req.setRetrievalProfile(retrievalProfile);
        req.setApplicableScope(hasText(applicableScope) ? applicableScope : properties.getApplicableScope());
        req.setTrustLevel(hasText(trustLevel) ? trustLevel : properties.getTrustLevel());
        req.setSourceTypes(sourceTypes);

        String url = properties.getBaseUrl() + "/api/kb/" + properties.getKbId() + "/search";
        Request.Builder rb = new Request.Builder().url(url).post(RequestBody.create(objectMapper.writeValueAsString(req), JSON));
        if (hasText(properties.getServiceToken())) rb.header("X-KB-Service-Token", properties.getServiceToken());

        try (Response response = client.newCall(rb.build()).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("knowledge-base-service HTTP " + response.code());
            }
            KbApiResponse<KbSearchResponse> apiResp = objectMapper.readValue(response.body().string(), RESP_TYPE);
            if (apiResp == null || !apiResp.isSuccess() || apiResp.getData() == null) {
                throw new IOException("knowledge-base-service INVALID_RESPONSE");
            }
            KbSearchResponse data = apiResp.getData();
            if (!Boolean.TRUE.equals(data.getSuccess()) || data.getRetrievalStatus() == null
                    || !List.of("HIT", "EMPTY", "NO_PUBLISHED_EVIDENCE").contains(data.getRetrievalStatus())
                    || data.getResults() == null) {
                throw new IOException("knowledge-base-service retrieval unavailable: " + data.getRetrievalStatus());
            }
            return data.getResults();
        } catch (IOException e) {
            log.warn("调用 knowledge-base-service 失败: errorType={}", e.getClass().getSimpleName());
            throw e;
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
