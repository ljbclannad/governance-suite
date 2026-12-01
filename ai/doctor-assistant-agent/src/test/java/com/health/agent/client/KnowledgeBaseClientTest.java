package com.health.agent.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.health.agent.config.KnowledgeBaseSearchProperties;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeBaseClientTest {
    @Test void sendsConfiguredServiceIdentityToKnowledgeBase() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            boolean authorized = "synthetic-kb-token".equals(exchange.getRequestHeaders().getFirst("X-KB-Service-Token"));
            byte[] response = "{\"success\":true,\"data\":{\"success\":true,\"retrievalStatus\":\"EMPTY\",\"results\":[]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(authorized ? 200 : 401, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            var props = new KnowledgeBaseSearchProperties();
            props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            props.setServiceToken("synthetic-kb-token");
            var client = new KnowledgeBaseClient(props, new ObjectMapper());
            assertTrue(client.searchMedicalKnowledge("合成身份验证", 3).isEmpty());
        } finally {
            server.stop(0);
        }
    }

    @Test void differentiatesUnavailableAndNormalEmptyWithoutRetrying() throws Exception {
        for (String status : new String[]{"UNAVAILABLE","EMPTY"}) {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            var count=new java.util.concurrent.atomic.AtomicInteger();
            server.createContext("/",exchange->{
                count.incrementAndGet();
                byte[] response=("{\"success\":true,\"data\":{\"success\":"+status.equals("EMPTY")
                        +",\"retrievalStatus\":\""+status+"\",\"results\":[]}}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,response.length);exchange.getResponseBody().write(response);exchange.close();
            });server.start();
            try {
                var props=new KnowledgeBaseSearchProperties();props.setKbId("kb1");props.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
                var client=new KnowledgeBaseClient(props,new ObjectMapper());
                if(status.equals("EMPTY"))assertTrue(client.searchMedicalKnowledge("合成问题",3).isEmpty());
                else assertThrows(IOException.class,()->client.searchMedicalKnowledge("合成问题",3));
                assertEquals(1,count.get());
            }finally{server.stop(0);}
        }
    }
}
