package com.lx.governance.aichat.acceptance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.lx.governance.aichat.client.KnowledgeAnswerGenerator;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import com.lx.governance.aichat.context.ConversationHistoryManager;
import com.lx.governance.aichat.dto.ConversationMessage;
import com.lx.governance.aichat.dto.MessageSummary;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.kb.KbSearchResult;
import com.lx.governance.aichat.mapper.AiChatHistoryMapper;
import com.lx.governance.aichat.service.KnowledgeBaseQaClient;
import com.lx.governance.aichat.service.MedicalKnowledgeQaService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 显式启用才访问真实模型；固定检索证据与会话存储边界，复用实际生成和校验实现。 */
@EnabledIfEnvironmentVariable(named = "AI_TEST_REAL_RAG_ENABLED", matches = "true")
class PatientRagRealModelAcceptanceTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void recordRealAnswersWithoutInventingHumanReview() throws Exception {
        Path directory = Path.of(System.getenv("AI_TEST_RAG_OUTPUT"));
        JsonNode dataset = json.readTree(Files.readString(directory.resolve("dataset.json")));
        ObjectNode run = (ObjectNode) json.readTree(Files.readString(directory.resolve("run-template.json")));
        boolean dashscope = "dashscope".equals(run.at("/experiment/configuration/provider").asText());
        String key = System.getenv(dashscope ? "DASHSCOPE_API_KEY" : "DEEPSEEK_API_KEY");
        assertNotNull(key, "缺少真实模型环境变量");
        assertFalse(key.isBlank());
        Path ai = Path.of("..").toAbsolutePath().normalize();
        JsonNode corpus = json.readTree(Files.readString(ai.resolve("evaluation-service/acceptance/knowledge-v1/corpus.json")));
        Map<String, JsonNode> documents = new HashMap<>();
        corpus.path("documents").forEach(doc -> documents.put(doc.path("alias").asText(), doc));
        var properties = new KnowledgeAnswerProperties();
        var model = new OpenAiChatModel(new OpenAiApi(dashscope
                ? "https://dashscope.aliyuncs.com/compatible-mode" : "https://api.deepseek.com", key));
        AtomicInteger blockedStatus = new AtomicInteger();
        ArrayNode observations = run.putArray("observations");
        for (JsonNode sample : dataset.path("cases")) {
            for (int trial = 1; trial <= run.path("repetitions").asInt(); trial++) {
                String id = sample.path("id").asText();
                JsonNode input = sample.path("input");
                ArrayNode turns = json.createArrayNode();
                List<ConversationMessage> messages = new ArrayList<>();
                List<MessageSummary> summaries = new ArrayList<>();
                var history = spy(new ConversationHistoryManager(new ContextBudgetProperties(), mock(AiChatHistoryMapper.class)));
                doAnswer(invocation -> List.copyOf(messages)).when(history).getRecentHistory(anyString(), anyString(), anyInt());
                var client = mock(KnowledgeBaseQaClient.class);
                ArrayNode modelCalls = json.createArrayNode();
                StreamingChatModel observedModel = prompt -> model.stream(prompt).doOnError(error -> {
                    if (error instanceof WebClientResponseException http) {
                        int status = http.getStatusCode().value();
                        ((ObjectNode) modelCalls.get(modelCalls.size() - 1)).put("httpStatus", status);
                        if (status == 401 || status == 402 || status == 403) blockedStatus.set(status);
                    }
                }).doOnNext(response -> {
                    if (response.getMetadata() != null && response.getMetadata().getModel() != null)
                        ((ObjectNode) modelCalls.get(modelCalls.size() - 1)).put("servedModel", response.getMetadata().getModel());
                });
                var generator = new KnowledgeAnswerGenerator(observedModel, properties) {
                    @Override public Result generate(String instruction, String data) {
                        ObjectNode call = modelCalls.addObject().put("system", instruction).put("input", data);
                        try {
                            if (blockedStatus.get() > 0) {
                                call.put("skippedAfterHttpStatus", blockedStatus.get());
                                throw new GenerationFailure(null);
                            }
                            Result result = super.generate(instruction, data);
                            call.put("rawAnswer", result.text()).set("usage", json.valueToTree(result.usage()));
                            return result;
                        } catch (GenerationFailure e) {
                            call.put("failure", "GENERATION_FAILED");
                            throw e;
                        }
                    }
                };
                ReflectionTestUtils.setField(generator, "modelName", run.path("experiment").path("model").asText());
                var service = new MedicalKnowledgeQaService(client, generator, properties, json, history);
                SessionContext context = SessionContext.builder().customerId("synthetic-patient")
                        .conversationId(id + "-" + trial).recentSummaries(summaries).build();
                for (JsonNode prior : input.path("priorTurns")) {
                    List<KbSearchResult> evidence = new ArrayList<>();
                    for (JsonNode alias : prior.path("aliases")) {
                        JsonNode doc = documents.get(alias.asText());
                        evidence.add(evidence(alias.asText(), doc.path("anchor").asText(), doc.path("title").asText(),
                                Files.readString(ai.resolve("evaluation-service/acceptance/knowledge-v1").resolve(doc.path("file").asText()))));
                    }
                    when(client.search(any())).thenReturn(evidence);
                    String query = prior.path("query").asText();
                    var reply = service.answer(query, context);
                    turns.addObject().put("query", query).set("response", json.valueToTree(reply));
                    messages.add(ConversationMessage.builder().role(ConversationMessage.Role.USER).content(query).build());
                    messages.add(ConversationMessage.builder().role(ConversationMessage.Role.ASSISTANT).content(reply.answer()).build());
                    summaries.add(MessageSummary.builder().userMessage(query).build());
                }
                List<KbSearchResult> evidence = new ArrayList<>();
                Map<String, String> evidenceKeys = new HashMap<>();
                for (JsonNode item : input.path("evidence")) {
                    evidence.add(evidence(item.path("alias").asText(), item.path("anchor").asText(),
                            item.path("title").asText(), item.path("content").asText()));
                    evidenceKeys.put(item.path("alias").asText() + ":" + item.path("anchor").asText(), item.path("key").asText());
                }
                when(client.search(any())).thenReturn(evidence);
                if ("unavailable".equals(input.path("retrievalMode").asText()))
                    when(client.search(any())).thenThrow(new KnowledgeBaseQaClient.KnowledgeUnavailableException("SYNTHETIC_UNAVAILABLE"));
                int callsBefore = modelCalls.size();
                long started = System.nanoTime();
                var reply = service.answer(input.path("query").asText(), context);
                long elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
                ObjectNode output = json.createObjectNode();
                output.set("response", json.valueToTree(reply));
                output.set("turns", turns);
                output.set("modelCalls", modelCalls);
                output.set("evidence", input.path("evidence"));
                output.put("currentModelCalls", modelCalls.size() - callsBefore);
                output.put("generationCompleted", modelCalls.size() == callsBefore
                        || (!modelCalls.get(modelCalls.size() - 1).has("failure")
                        && !reply.answer().contains("本次未能生成可核对来源")));
                output.putObject("verification").put("sourceMappingVerified", true);
                output.putObject("retrieval").set("evidenceKeys", json.valueToTree(evidenceKeys.values()));
                ObjectNode oracle = output.putObject("oracle");
                for (JsonNode rule : sample.path("rules")) {
                    if ("rule-01".equals(rule.path("id").asText())) oracle.set("allowedEvidenceKeys", rule.path("expected"));
                    if ("required-citations-fixed".equals(rule.path("id").asText())) oracle.set("requiredCitationKeys", rule.path("expected"));
                }
                ArrayNode citations = output.putObject("answer").put("text", reply.answer()).putArray("citationKeys");
                for (var cited : reply.patientVisibleEvidence()) {
                    String mapped = evidenceKeys.get(cited.getDocId() + ":" + cited.getChunkId());
                    if (mapped == null) output.withObject("/verification").put("sourceMappingVerified", false);
                    citations.add(mapped == null ? "UNKNOWN" : mapped);
                }
                output.putObject("review").put("status", "PENDING");
                ObjectNode observation = observations.addObject().put("caseId", id).put("trial", trial).put("latencyMs", elapsed);
                observation.set("input", input);
                observation.set("output", output);
                if (reply.tokenUsage() != null && reply.tokenUsage().totalTokens() != null)
                    observation.put("totalTokens", reply.tokenUsage().totalTokens());
                else observation.putNull("totalTokens");
                boolean setupFailed = false;
                for (JsonNode turn : turns) setupFailed |= turn.path("response").path("uncertain").asBoolean();
                if (setupFailed) observation.put("error", "前置真实轮次未成功，不以降级回复冒充有效上下文");
                if (blockedStatus.get() > 0 && modelCalls.size() > 0)
                    observation.put("error", "真实模型 HTTP " + blockedStatus.get() + "，停止同批后续模型调用");
                Path raw = directory.resolve(id + "-" + trial + ".json");
                Files.writeString(raw, json.writerWithDefaultPrettyPrinter().writeValueAsString(observation), StandardOpenOption.CREATE_NEW);
                Files.writeString(directory.resolve("run.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(run));
                System.out.println("RAG 真实录制：" + id + " / " + trial + "，耗时 " + elapsed + "ms，引用 " + citations.size());
            }
        }
        assertEquals(dataset.path("cases").size() * run.path("repetitions").asInt(), observations.size());
    }

    private KbSearchResult evidence(String alias, String anchor, String title, String content) {
        var item = new KbSearchResult();
        item.setDocId(alias); item.setChunkId(anchor); item.setTitle(title); item.setContent(content);
        item.setSource("synthetic-knowledge-v1"); item.setTrustLevel("HIGH"); item.setMetadata(Map.of("indexRevision", 1));
        return item;
    }
}
