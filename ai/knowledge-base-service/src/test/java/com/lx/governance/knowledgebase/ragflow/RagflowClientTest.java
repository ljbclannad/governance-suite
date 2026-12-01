package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RagflowClientTest {
    HttpServer server;
    RagflowProperties props;
    ObjectMapper json=new ObjectMapper();
    AtomicInteger calls=new AtomicInteger();
    Function<String,String> response;
    int status=200;
    String received;
    @BeforeEach void start() throws Exception {
        props=new RagflowProperties();props.setApiKey("synthetic-key");
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();received=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            assertEquals("Bearer synthetic-key",exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body=response.apply(exchange.getRequestURI().toString()).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();props.setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
    }
    @AfterEach void stop() { server.stop(0); }
    @Test void writesMetadataOnlyToSelectedDocument() throws Exception {
        response=path->{assertEquals("/api/v1/datasets/d1/documents/doc1",path);return "{\"code\":0,\"data\":{}}";};
        new RagflowClient(props,json).updateSourceMetadata("d1","doc1",Map.of("publisher","合成机构","pageStart",4));
        assertEquals("合成机构",json.readTree(received).path("meta_fields").path("publisher").asText());
        assertEquals(1,calls.get());
    }
    @Test void checksBusinessCodeEvenOnHttp200AndDoesNotRetry() {
        response=path->"{\"code\":109,\"message\":\"synthetic secret\"}";
        var error=assertThrows(RagflowException.class,()->new RagflowClient(props,json).retrieve(Map.of("question","合成问题")));
        assertEquals("BUSINESS_109",error.code());assertFalse(error.retryable());assertEquals(1,calls.get());
        assertFalse(error.getMessage().contains("secret"));
    }
    @Test void checksHttpCodeAndMalformedEnvelope() {
        status=503;response=path->"{}";
        assertTrue(assertThrows(RagflowException.class,()->new RagflowClient(props,json).retrieve(Map.of())).retryable());
        status=200;
        assertEquals("INVALID_ENVELOPE",assertThrows(RagflowException.class,()->new RagflowClient(props,json).retrieve(Map.of())).code());
    }
    @Test void readsEveryChunkPageWithoutUsingUnlimitedPageSize() {
        response=path->{
            try {
                assertTrue(path.contains("page_size=100"));
                List<Map<String,Object>> rows=new ArrayList<>();
                if(path.contains("page=1&"))for(int i=0;i<100;i++)rows.add(Map.of("id","c"+i));
                else rows.add(Map.of("id","last"));
                return json.writeValueAsString(Map.of("code",0,"data",Map.of("chunks",rows,"total",101)));
            }catch(Exception e){throw new RuntimeException(e);}
        };
        assertEquals(101,new RagflowClient(props,json).chunks("d1","doc1").size());assertEquals(2,calls.get());
    }
    @Test void paginationMismatchIsNotAcceptedAsCompleteIndex() {
        response=path->"{\"code\":0,\"data\":{\"chunks\":[{\"id\":\"c1\"}],\"total\":2}}";
        assertEquals("INCOMPLETE_PAGINATION",assertThrows(RagflowException.class,()->new RagflowClient(props,json).chunks("d1","doc1")).code());
    }
    @Test void requestTimeoutIsBounded() {
        props.setSearchTimeout(Duration.ofMillis(30));
        response=path->{try{Thread.sleep(150);}catch(InterruptedException e){Thread.currentThread().interrupt();}return "{\"code\":0,\"data\":{\"chunks\":[]}}";};
        assertEquals("TIMEOUT",assertThrows(RagflowException.class,()->new RagflowClient(props,json).retrieve(Map.of())).code());
    }
    @Test void createUsesCanonicalDatasetFieldsAndExplicitModel() throws Exception {
        props.setEmbeddingModel("synthetic-embedding");response=path->"{\"code\":0,\"data\":{\"id\":\"dataset1\"}}";
        assertEquals("dataset1",new RagflowClient(props,json).createDataset("kb_test"));
        var body=json.readTree(received);assertEquals(1,body.path("parse_type").asInt());
        assertEquals("general",body.path("parser_id").asText());assertEquals("synthetic-embedding",body.path("embedding_model").asText());
    }

    @Test void parserJsonReachesRemoteWithoutChangingComponentKeysOrArrayTypes() throws Exception {
        props.setEmbeddingModel("synthetic-embedding");
        props.setParserConfigJson("{\"GeneralChunker:SixApplesFall\":{\"chunk_token_size\":128,\"delimiters\":[\"\\n\",\"。\"],\"enable_children\":false}}");
        response=path->"{\"code\":0,\"data\":{\"id\":\"dataset1\"}}";
        new RagflowClient(props,json).createDataset("kb_test");
        assertEquals(json.readTree(props.getParserConfigJson()), json.readTree(received).path("parser_config"));
    }

    @Test void malformedParserConfigurationFailsBeforeAnyRemoteWrite() {
        props.setEmbeddingModel("synthetic-embedding");
        for (String value : List.of("[]", "null", "{broken", "")) {
            props.setParserConfigJson(value);
            assertEquals("INVALID_PARSER_CONFIGURATION", assertThrows(RagflowException.class,
                    () -> new RagflowClient(props,json).validateDatasetConfiguration()).code());
        }
        assertEquals(0,calls.get());
    }
}
