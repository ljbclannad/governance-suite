package com.lx.governance.aichat.service;

import com.lx.governance.aichat.dto.kb.KbSearchRequest;
import com.lx.governance.aichat.config.RestClientConfig;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class KnowledgeBaseQaClientTest {
    @Test void configuredServiceIdentityIsSentOverRealHttp() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/kb/kb1/search", exchange -> {
            boolean authenticated = "synthetic-kb-service-token".equals(exchange.getRequestHeaders().getFirst("X-KB-Service-Token"));
            byte[] body = "{\"success\":true,\"data\":{\"success\":true,\"retrievalStatus\":\"EMPTY\",\"results\":[]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(authenticated ? 200 : 401, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
            TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
                    "ai-chat.kb.base-url=http://127.0.0.1:" + server.getAddress().getPort(),
                    "ai-chat.kb.service-token=synthetic-kb-service-token");
            context.register(RestClientConfig.class);
            context.refresh();
            var client = new KnowledgeBaseQaClient(context.getBean("knowledgeBaseRestClient", RestClient.class), true, "kb1");
            assertTrue(client.search(new KbSearchRequest()).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test void validatesRetrievalStatusAndRejectsMissingStatus() {
        for (String data : new String[]{"{\"success\":false,\"retrievalStatus\":\"UNAVAILABLE\",\"results\":[]}",
                "{\"success\":true,\"results\":[]}"}) {
            var builder=RestClient.builder().baseUrl("http://kb.test");
            var server=MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://kb.test/api/kb/kb1/search"))
                    .andRespond(withSuccess("{\"success\":true,\"data\":"+data+"}",MediaType.APPLICATION_JSON));
            var client=new KnowledgeBaseQaClient(builder.build(),true,"kb1");
            assertThrows(KnowledgeBaseQaClient.KnowledgeUnavailableException.class,()->client.search(new KbSearchRequest()));
            server.verify();
        }
    }
    @Test void acceptsExplicitNormalEmptyResult() {
        var builder=RestClient.builder().baseUrl("http://kb.test");
        var server=MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://kb.test/api/kb/kb1/search"))
                .andRespond(withSuccess("{\"success\":true,\"data\":{\"success\":true,\"retrievalStatus\":\"EMPTY\",\"results\":[]}}",MediaType.APPLICATION_JSON));
        assertTrue(new KnowledgeBaseQaClient(builder.build(),true,"kb1").search(new KbSearchRequest()).isEmpty());
        server.verify();
    }
}
