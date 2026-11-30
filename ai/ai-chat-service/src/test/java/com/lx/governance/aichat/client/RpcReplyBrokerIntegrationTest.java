package com.lx.governance.aichat.client;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.web.client.RestClientException;
import java.net.SocketTimeoutException;
import com.sun.net.httpserver.HttpServer;
import com.lx.governance.aichat.config.RestClientConfig;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 原 Broker 集成测试入口改为本地 HTTP 超时回归，无需外部基础设施。 */
class RpcReplyBrokerIntegrationTest {
    @Test
    void configuredReadTimeoutAppliesToBothClientsAndNextRequestCanRecover() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                if (!exchange.getRequestURI().getPath().contains("recovered")) {
                    Thread.sleep(1000);
                }
                String data = exchange.getRequestMethod().equals("POST") ? "[]" : "{}";
                byte[] body = ("{\"success\":true,\"data\":" + data + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException expectedAfterTimeout) {
                // 客户端已因超时关闭连接。
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var config = new RestClientConfig();
            var profile = new UserProfileClientFixed(config.userProfileRestClient(base, 200, "synthetic"));
            var memory = new VectorMemoryClientFixed(mock(RabbitTemplate.class),
                    config.vectorMemoryRestClient(base, 200, "synthetic"));
            assertInstanceOf(SocketTimeoutException.class, assertThrows(RestClientException.class,
                    () -> profile.requestUserProfile("slow")).getMostSpecificCause());
            assertInstanceOf(SocketTimeoutException.class, assertThrows(RestClientException.class,
                    () -> memory.requestMemories("g", "p", "q", 5)).getMostSpecificCause());
            assertNotNull(profile.requestUserProfile("recovered"));
            var recoveredMemory = new VectorMemoryClientFixed(mock(RabbitTemplate.class),
                    config.vectorMemoryRestClient(base + "/recovered", 200, "synthetic"));
            assertTrue(recoveredMemory.requestMemories("g", "p", "q", 5).isEmpty());
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
