package com.lx.governance.knowledgebase.ragflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 在外部 HTTP 边界证明“远端已接收、尚未应答”的强停关卡确实生效。 */
class RagflowCrashFixtureTest {
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Test void acceptedCreateRemainsWithoutAcknowledgementUntilReleased() throws Exception {
        try (RagflowCrashControl fixture = new RagflowCrashControl()) {
            control(fixture, "{\"action\":\"arm\",\"stage\":\"CREATE\"}");
            HttpRequest create = HttpRequest.newBuilder(URI.create(fixture.baseUrl() + "/api/v1/datasets"))
                    .header("Authorization", "Bearer synthetic-key").header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"synthetic-crash-kb\"}")).build();
            CompletableFuture<HttpResponse<String>> response = http.sendAsync(create, HttpResponse.BodyHandlers.ofString());
            JsonNode accepted = awaitHit(fixture);
            assertEquals(1, accepted.path("datasets").path("synthetic-crash-kb").path("datasetCount").asInt());
            assertEquals(1, accepted.path("datasets").path("synthetic-crash-kb").path("createCalls").asInt());
            assertThrows(TimeoutException.class, () -> response.get(150, TimeUnit.MILLISECONDS));
            assertEquals(400, controlStatus(fixture, "{\"action\":\"arm\",\"stage\":\"UPLOAD\"}"),
                    "未释放的关卡不能被新 arm 覆盖并遗留等待线程");
            control(fixture, "{\"action\":\"release\"}");
            assertEquals(200, response.get(2, TimeUnit.SECONDS).statusCode());
        }
    }

    @Test void duplicateDatasetsRemainCountedAndHiddenDocumentsStillExistRemotely() throws Exception {
        try (RagflowCrashControl fixture = new RagflowCrashControl()) {
            RagflowProperties properties = new RagflowProperties();
            properties.setBaseUrl(fixture.baseUrl()); properties.setApiKey("synthetic-key");
            properties.setEmbeddingModel("synthetic-embedding");
            RagflowClient client = new RagflowClient(properties, json);
            String first = client.createDataset("synthetic-duplicate-kb");
            String second = client.createDataset("synthetic-duplicate-kb");
            assertNotEquals(first, second);
            Path original = Files.createTempFile("synthetic-crash-fixture-", ".txt");
            Files.writeString(original, "合成关卡验收材料");
            client.upload(first, "synthetic-doc.txt", original);
            client.upload(second, "synthetic-doc.txt", original);
            JsonNode counts = status(fixture).path("datasets").path("synthetic-duplicate-kb");
            assertEquals(2, counts.path("datasetCount").asInt());
            assertEquals(2, counts.path("createCalls").asInt());
            assertEquals(2, counts.path("documentCount").asInt());
            assertEquals(2, counts.path("uploadCalls").asInt());
            control(fixture, "{\"action\":\"visibility\",\"kbId\":\"synthetic-duplicate-kb\",\"documentsVisible\":false}");
            assertNull(client.findDocument(first, "synthetic-doc.txt"));
            assertEquals(2, status(fixture).path("datasets").path("synthetic-duplicate-kb").path("documentCount").asInt());
            control(fixture, "{\"action\":\"visibility\",\"kbId\":\"synthetic-duplicate-kb\",\"documentsVisible\":true}");
            assertNotNull(client.findDocument(first, "synthetic-doc.txt"));
        }
    }

    private void control(RagflowCrashControl fixture, String request) throws Exception {
        assertEquals(200, controlStatus(fixture, request));
    }

    private int controlStatus(RagflowCrashControl fixture, String request) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(fixture.controlUrl()))
                .header("X-Fixture-Control-Token", fixture.token()).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(request)).build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private JsonNode status(RagflowCrashControl fixture) throws Exception {
        return json.readTree(http.send(HttpRequest.newBuilder(URI.create(fixture.statusUrl()))
                .header("X-Fixture-Control-Token", fixture.token()).GET().build(), HttpResponse.BodyHandlers.ofString()).body());
    }

    private JsonNode awaitHit(RagflowCrashControl fixture) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        do {
            JsonNode result = status(fixture);
            if (result.path("barrier").path("hit").asBoolean()) return result;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("未命中已接收关卡");
    }
}
