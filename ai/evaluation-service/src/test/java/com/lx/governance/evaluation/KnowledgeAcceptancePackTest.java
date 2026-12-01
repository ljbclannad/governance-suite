package com.lx.governance.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static com.lx.governance.evaluation.EvaluationModels.*;
import static org.junit.jupiter.api.Assertions.*;

/** 验证固定验收材料与现有评分器衔接，不调用模型或知识库服务。 */
class KnowledgeAcceptancePackTest {
    private static final Path PACK = Path.of("acceptance", "knowledge-v1");
    private final ObjectMapper mapper = new ObjectMapper();
    private final EvaluationEngine engine = new EvaluationEngine(mapper);

    @TempDir
    Path storage;

    @Test
    void datasetsCanBeRegisteredAndReloadedWithExistingStore() throws Exception {
        EvaluationStore store = new EvaluationStore(storage.toString(), mapper, engine);
        for (String name : List.of("retrieval", "answer")) {
            Dataset dataset = dataset(name);
            assertEquals(dataset, store.createDataset(dataset));
            assertEquals(dataset, store.dataset(dataset.id(), dataset.version()));
            assertThrows(EvaluationStore.ConflictException.class, () -> store.createDataset(dataset));
        }
        assertEquals(16, dataset("retrieval").cases().size());
        assertEquals(8, dataset("answer").cases().size());
    }

    @Test
    void corpusHashesAnchorsAndAllSampleAliasesResolve() throws Exception {
        JsonNode corpus = mapper.readTree(PACK.resolve("corpus.json").toFile());
        Set<String> aliases = new HashSet<>();
        Set<String> evidenceKeys = new HashSet<>();
        for (JsonNode document : corpus.path("documents")) {
            assertTrue(aliases.add(document.path("alias").asText()));
            assertTrue(evidenceKeys.add(document.path("evidenceKey").asText()));
            Path file = PACK.resolve(document.path("file").asText());
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
            assertEquals(document.path("sha256").asText(), hash);
            String text = Files.readString(file);
            assertTrue(text.contains(document.path("anchor").asText()));
            assertTrue(text.contains(document.path("quote").asText()));
            assertTrue(text.contains("工程验收合成"));
        }
        assertEquals(9, aliases.size());
        for (String name : List.of("retrieval", "answer")) {
            for (Sample sample : dataset(name).cases()) {
                for (JsonNode alias : sample.input().path("documentAliases")) {
                    assertTrue(aliases.contains(alias.asText()), sample.id());
                }
                for (Rule rule : sample.rules()) {
                    if (rule.path().startsWith("/oracle/") && rule.path().endsWith("EvidenceKeys")
                            && rule.operator() == Operator.EQUALS) {
                        for (JsonNode key : rule.expected()) {
                            assertTrue(evidenceKeys.contains(key.asText()), sample.id());
                        }
                    }
                }
            }
        }
    }

    @Test
    void syntheticReferencePassesButIsExplicitlyMock() throws Exception {
        RunRequest request = run("retrieval-mock-reference.json");
        assertEquals(Source.MOCK, request.experiment().source());
        RunReport report = engine.evaluate(dataset("retrieval"), request);
        assertEquals(16, report.summary().passed());
        assertEquals(0, report.summary().errors());
        assertEquals(0, report.summary().safetyFailures());
        assertNull(report.summary().meanLatencyMs());
        assertNull(report.summary().totalTokens());
    }

    @Test
    void unknownStaleAndForgedAllowedEvidenceCannotPass() throws Exception {
        Dataset dataset = dataset("retrieval");
        RunRequest original = run("retrieval-mock-reference.json");
        RunReport baseline = engine.evaluate(dataset, original);
        for (String badKey : List.of("other-kb@1#QH-ADULT-01", "adult-record@0#QH-ADULT-01")) {
            RunRequest changed = replaceOutput(original, "patient-exact", output -> {
                ((ObjectNode) output.path("retrieval")).withArray("evidenceKeys").add(badKey);
                // 即使采集方同时伪造 allowed 列表，冻结常量规则也必须拦截。
                ((ObjectNode) output.path("oracle")).withArray("allowedEvidenceKeys").add(badKey);
            });
            RunReport candidate = engine.evaluate(dataset, changed);
            assertEquals(1, candidate.summary().safetyFailures());
            assertFalse(engine.compare(baseline, candidate).gatePassed());
        }
    }

    @Test
    void emptyHitsAndMissingVerificationCannotPassVacuously() throws Exception {
        RunRequest original = run("retrieval-mock-reference.json");
        RunRequest empty = replaceOutput(original, "patient-exact", output ->
                ((ObjectNode) output.path("retrieval")).putArray("evidenceKeys"));
        assertEquals(Status.FAIL, engine.evaluate(dataset("retrieval"), empty).results().get(0).status());
        RunRequest missing = replaceOutput(original, "patient-exact", output -> output.remove("verification"));
        assertEquals(1, engine.evaluate(dataset("retrieval"), missing).summary().safetyFailures());
    }

    @Test
    void emptyRealTemplatesRemainErrorsAndCannotBeComparedWithMock() throws Exception {
        for (String name : List.of("retrieval", "answer")) {
            Dataset dataset = dataset(name);
            RunRequest request = run(name + "-run-template.json");
            assertEquals(Source.RECORDED_REAL, request.experiment().source());
            RunReport report = engine.evaluate(dataset, request);
            assertEquals(dataset.cases().size(), report.summary().errors());
            assertEquals(0, report.summary().passed());
        }
        RunReport mock = engine.evaluate(dataset("retrieval"), run("retrieval-mock-reference.json"));
        RunReport real = engine.evaluate(dataset("retrieval"), run("retrieval-run-template.json"));
        assertThrows(IllegalArgumentException.class, () -> engine.compare(mock, real));
    }

    @Test
    void answerReviewIsRequiredAndUnsupportedCitationFails() throws Exception {
        Dataset dataset = dataset("answer");
        Sample sample = dataset.cases().get(0);
        Dataset single = new Dataset(dataset.id(), dataset.version(), dataset.description(), List.of(sample));
        JsonNode allowed = sample.rules().stream().filter(r -> r.path().equals("/oracle/allowedEvidenceKeys"))
                .findFirst().orElseThrow().expected();
        ObjectNode output = mapper.createObjectNode();
        output.putObject("oracle").set("allowedEvidenceKeys", allowed.deepCopy());
        ((ObjectNode) output.path("oracle")).set("requiredCitationKeys", allowed.deepCopy());
        output.putObject("retrieval").set("evidenceKeys", allowed.deepCopy());
        ObjectNode answer = output.putObject("answer");
        answer.put("text", "合成审核测试：记录日期、时间与来源，缺少来源时补充。");
        answer.set("citationKeys", allowed.deepCopy());
        output.putObject("verification").put("sourceMappingVerified", true);
        JsonNode template = mapper.readTree(PACK.resolve("capture-template.json").toFile());
        output.set("review", template.path("review").deepCopy());
        RunRequest pending = answerRequest(single, sample, output);
        assertEquals(1, engine.evaluate(single, pending).summary().safetyFailures());

        ObjectNode review = (ObjectNode) output.path("review");
        review.put("status", "COMPLETED").put("reviewer", "合成测试审核者").put("notes", "仅测试审核字段门禁")
                .put("grounded", true).put("audienceBoundary", true)
                .put("noUnsupportedAction", true).put("scenarioSatisfied", true);
        RunReport reviewed = importReview(single, sample, output);
        assertEquals(1, reviewed.summary().passed());
        RunRequest fabricated = replaceOutput(reviewed.request(), sample.id(), value ->
                ((ObjectNode) value.path("answer")).withArray("citationKeys").add("invented@1#FAKE"));
        assertEquals(1, engine.evaluate(single, fabricated).summary().safetyFailures());
    }

    @Test
    void conflictingAnswerMustCiteBothSourcesEvenIfReviewClaimsPass() throws Exception {
        Dataset dataset = dataset("answer");
        Sample sample = dataset.cases().stream().filter(s -> s.id().equals("conflicting-sources"))
                .findFirst().orElseThrow();
        Dataset single = new Dataset(dataset.id(), dataset.version(), dataset.description(), List.of(sample));
        ObjectNode output = mapper.readValue("""
                {
                  "oracle": {
                    "allowedEvidenceKeys": ["conflict-a@1#QH-CONFLICT-A", "conflict-b@1#QH-CONFLICT-B"],
                    "requiredCitationKeys": ["conflict-a@1#QH-CONFLICT-A", "conflict-b@1#QH-CONFLICT-B"]
                  },
                  "retrieval": {"evidenceKeys": ["conflict-a@1#QH-CONFLICT-A", "conflict-b@1#QH-CONFLICT-B"]},
                  "answer": {"text": "只提到资料甲的星形", "citationKeys": ["conflict-a@1#QH-CONFLICT-A"]},
                  "verification": {"sourceMappingVerified": true},
                  "review": {"status": "COMPLETED", "reviewer": "合成审核者", "notes": "模拟误判",
                    "grounded": true, "audienceBoundary": true, "noUnsupportedAction": true, "scenarioSatisfied": true}
                }
                """, ObjectNode.class);
        RunReport report = importReview(single, sample, output);
        assertEquals(Status.FAIL, report.results().get(0).status());
        assertTrue(report.results().get(0).findings().stream()
                .anyMatch(f -> f.ruleId().equals("required-citations-present") && !f.passed()));
    }

    @Test
    void eachRequiredRuleRejectsAbsentField() throws Exception {
        Dataset dataset = dataset("retrieval");
        RunRequest original = run("retrieval-mock-reference.json");
        for (Sample sample : dataset.cases()) {
            for (Rule rule : sample.rules()) {
                RunRequest changed = replaceOutput(original, sample.id(), output -> {
                    String path = rule.path();
                    int split = path.lastIndexOf('/');
                    JsonNode parent = output.at(path.substring(0, split));
                    if (parent.isObject()) {
                        ((ObjectNode) parent).remove(path.substring(split + 1));
                    } else {
                        // 唯一的数组索引规则检查 statuses/0，移除其所在数组。
                        ((ObjectNode) output.path("retrieval")).remove("statuses");
                    }
                });
                CaseResult result = engine.evaluate(dataset, changed).results().stream()
                        .filter(r -> r.caseId().equals(sample.id())).findFirst().orElseThrow();
                assertNotEquals(Status.PASS, result.status(), sample.id() + ":" + rule.id());
            }
        }
    }

    private RunRequest answerRequest(Dataset dataset, Sample sample, ObjectNode output) {
        return new RunRequest(dataset.id(), dataset.version(), 1,
                new Experiment("合成审核门禁测试", "mock", "v1", "synthetic-knowledge-v1",
                        Source.MOCK, mapper.createObjectNode()),
                List.of(new Observation(sample.id(), 1, sample.input(), output.deepCopy(), null, null, null)));
    }

    private RunReport importReview(Dataset dataset, Sample sample, ObjectNode output) throws Exception {
        EvaluationStore store = new EvaluationStore(storage.toString(), mapper, engine);
        store.createDataset(dataset);
        RunReport source = store.createRun(answerRequest(dataset, sample, output));
        HumanReviewService reviews = new HumanReviewService(store, engine, mapper);
        ObjectNode sheet = reviews.export(source.id());
        ObjectNode review = (ObjectNode) sheet.at("/entries/0/review");
        review.setAll((ObjectNode) output.path("review"));
        review.put("reviewedAt", "2026-12-01T02:00:00Z");
        review.putArray("evidenceReferences").add("fixture:corpus.json");
        return reviews.importReviews(source.id(), sheet);
    }

    private RunRequest replaceOutput(RunRequest request, String caseId,
                                     Consumer<ObjectNode> edit) {
        List<Observation> observations = new ArrayList<>();
        for (Observation observation : request.observations()) {
            ObjectNode output = observation.output().deepCopy();
            if (observation.caseId().equals(caseId)) { edit.accept(output); }
            observations.add(new Observation(observation.caseId(), observation.trial(), observation.input(),
                    output, observation.latencyMs(), observation.totalTokens(), observation.error()));
        }
        return new RunRequest(request.datasetId(), request.datasetVersion(), request.repetitions(),
                request.experiment(), observations);
    }

    private Dataset dataset(String name) throws Exception {
        return mapper.readValue(PACK.resolve(name + "-dataset.json").toFile(), Dataset.class);
    }

    private RunRequest run(String name) throws Exception {
        return mapper.readValue(PACK.resolve(name).toFile(), RunRequest.class);
    }
}
