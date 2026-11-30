package com.lx.governance.aichat.client;

import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import com.lx.governance.aichat.dto.StructuredMemoryQuery;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

/** 原 RPC 回归入口：现在验证同步 HTTP 查询，查询不接触 RabbitMQ。 */
class RpcReplyIsolationTest {
    @Test
    void profilePreservesSuccessEmptyMissingAndFailureSemantics() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://profile")
                .defaultHeader("X-AI-Context-Token", "synthetic-token");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new UserProfileClientFixed(builder.build());
        server.expect(requestTo("http://profile/internal/profiles/synthetic-patient"))
                .andExpect(method(HttpMethod.GET)).andExpect(header("X-AI-Context-Token", "synthetic-token"))
                .andExpect(header("X-Correlation-Id", org.hamcrest.Matchers.not(org.hamcrest.Matchers.isEmptyString())))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"basicInfo\":{\"customerId\":\"synthetic-patient\",\"age\":30}}}", MediaType.APPLICATION_JSON));
        assertEquals(30, client.requestUserProfile("synthetic-patient").getBasicInfo().get("age"));
        server.verify();
        for (String body : List.of("{\"success\":true,\"data\":{}}", "{\"success\":false}", "{\"data\":{}}", "{\"success\":true}")) {
            server.reset();
            server.expect(requestTo("http://profile/internal/profiles/p"))
                    .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
            if (body.equals("{\"success\":true,\"data\":{}}")) {
                assertNotNull(client.requestUserProfile("p"));
            } else {
                assertThrows(IllegalStateException.class, () -> client.requestUserProfile("p"));
            }
            server.verify();
        }
        server.reset();
        server.expect(anything()).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThrows(RestClientException.class, () -> client.requestUserProfile("p"));
        server.verify();
    }

    @Test
    void memoryPreservesStructuredFiltersAndKeepsExtractionAsync() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://memory");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RabbitTemplate rabbit = mock(RabbitTemplate.class);
        var client = new VectorMemoryClientFixed(rabbit, builder.build());
        var structured = StructuredMemoryQuery.builder().semanticQuery("合成检索词")
                .filter(StructuredMemoryQuery.MemoryFilter.builder().memoryTypes(Set.of("DIET"))
                        .minConfidence(0.8).verifiedOnly(true).recentDays(7).build()).build();
        server.expect(requestTo("http://memory/internal/memories/search"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.groupId").value("g"))
                .andExpect(jsonPath("$.customerId").value("p"))
                .andExpect(jsonPath("$.topK").value(10))
                .andExpect(jsonPath("$.structuredQuery.semanticQuery").value("合成检索词"))
                .andExpect(jsonPath("$.structuredQuery.filter.memoryTypes[0]").value("DIET"))
                .andExpect(jsonPath("$.structuredQuery.filter.minConfidence").value(0.8))
                .andExpect(jsonPath("$.structuredQuery.filter.verifiedOnly").value(true))
                .andExpect(jsonPath("$.structuredQuery.filter.recentDays").value(7))
                .andRespond(withSuccess("{\"success\":true,\"data\":[{\"id\":1,\"content\":\"合成记忆\",\"similarity\":0.9}]}", MediaType.APPLICATION_JSON));
        var result = client.requestMemories("g", "p", "原始问题", 10, Set.of("DIET"), 0.8, true, 7, structured);
        assertEquals("合成记忆", result.get(0).getContent());
        verifyNoInteractions(rabbit);
        server.verify();
        client.triggerMemoryExtraction("g", "p", "合成提问", "合成回复");
        verify(rabbit).convertAndSend(eq("memory.extraction.queue"), any(Object.class));
    }

    @Test
    void memoryRejectsInvalidResponsesAndPropagatesTimeout() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://memory");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        var client = new VectorMemoryClientFixed(mock(RabbitTemplate.class), builder.build());
        for (String body : List.of("{\"success\":true,\"data\":[]}", "{\"success\":false}", "{\"success\":true}")) {
            server.reset();
            server.expect(anything()).andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
            if (body.contains("[]")) {
                assertTrue(client.requestMemories("g", "p", "q", 5).isEmpty());
            } else {
                assertThrows(IllegalStateException.class, () -> client.requestMemories("g", "p", "q", 5));
            }
            server.verify();
        }
        server.reset();
        server.expect(anything()).andRespond(withException(new SocketTimeoutException("合成超时")));
        assertThrows(RestClientException.class, () -> client.requestMemories("g", "p", "q", 5));
        server.verify();
    }
}
