package com.lx.governance.aichat.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.web.client.RestClient;

/**
 * RestClient configuration for AI API integration
 */
@Configuration
public class RestClientConfig {

    @Value("${ai-chat.agent.timeout-ms:15000}")
    private int doctorAssistantAgentTimeoutMs;

    @Value("${spring.ai.openai.connect-timeout:5s}")
    private Duration openAiConnectTimeout;

    @Value("${spring.ai.openai.read-timeout:60s}")
    private Duration openAiReadTimeout;

    @Value("${ai-chat.kb.base-url:http://localhost:8103}")
    private String knowledgeBaseBaseUrl;

    @Value("${ai-chat.kb.timeout-ms:10000}")
    private int knowledgeBaseTimeoutMs;

    @Bean
    public RestClient doctorAssistantAgentRestClient() {
        return RestClient.builder()
                .defaultHeader("Content-Type", "application/json")
                .requestFactory(clientHttpRequestFactory(doctorAssistantAgentTimeoutMs))
                .build();
    }

    @Bean
    public RestClient knowledgeBaseRestClient(@Value("${ai-chat.kb.service-token:}") String serviceToken) {
        return RestClient.builder()
                .baseUrl(knowledgeBaseBaseUrl)
                .defaultHeader("Content-Type", "application/json")
                .defaultHeader("X-KB-Service-Token", serviceToken)
                .requestFactory(clientHttpRequestFactory(knowledgeBaseTimeoutMs))
                .build();
    }

    @Bean
    public RestClient userProfileRestClient(
            @Value("${ai-chat.profile.base-url:http://localhost:8101}") String baseUrl,
            @Value("${service.timeout.user-profile:5000}") int timeout,
            @Value("${ai-context.service-token:}") String token) {
        return contextRestClient(baseUrl, timeout, token);
    }

    @Bean
    public RestClient vectorMemoryRestClient(
            @Value("${ai-chat.memory.base-url:http://localhost:8102}") String baseUrl,
            @Value("${service.timeout.vector-memory:5000}") int timeout,
            @Value("${ai-context.service-token:}") String token) {
        return contextRestClient(baseUrl, timeout, token);
    }

    private RestClient contextRestClient(String baseUrl, int timeout, String token) {
        return RestClient.builder().baseUrl(baseUrl)
                .defaultHeader("X-AI-Context-Token", token)
                .requestFactory(clientHttpRequestFactory(timeout))
                .build();
    }

    /**
     * Customize the prototype RestClient.Builder used by Spring AI's OpenAI client.
     */
    @Bean
    public RestClientCustomizer openAiRestClientCustomizer() {
        return builder -> builder.requestFactory(ClientHttpRequestFactories.get(
                ClientHttpRequestFactorySettings.DEFAULTS
                        .withConnectTimeout(openAiConnectTimeout)
                        .withReadTimeout(openAiReadTimeout)));
    }

    /**
     * Create HTTP request factory with timeout configuration
     */
    private ClientHttpRequestFactory clientHttpRequestFactory(int timeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        return factory;
    }
}
