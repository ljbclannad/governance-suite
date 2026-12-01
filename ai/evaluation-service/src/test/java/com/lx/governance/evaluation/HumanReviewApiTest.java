package com.lx.governance.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static com.lx.governance.evaluation.EvaluationModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class HumanReviewApiTest {
    private static final Path DIRECTORY = temporaryDirectory();
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("evaluation.storage-directory", DIRECTORY::toString);
    }

    @Test
    void blankReviewCannotPassAnswerAcceptance() throws Exception {
        RunReport report = createRun();
        assertEquals(Status.FAIL, report.results().get(0).status());
        assertEquals(1, report.summary().safetyFailures());
    }

    @Test
    void exportsPendingSheetAndImportsAsNewImmutableReport() throws Exception {
        RunReport original = createRun();
        ObjectNode sheet = export(original.id());
        assertEquals("PENDING", sheet.at("/entries/0/review/status").asText());
        assertTrue(sheet.at("/entries/0/review/reviewer").isNull());
        assertFalse(sheet.at("/entries/0/output").has("review"));
        complete(sheet);
        RunReport reviewed = importSheet(original.id(), sheet);
        assertEquals(1, reviewed.summary().passed());
        assertNotEquals(original.id(), reviewed.id());
        assertEquals(original.id(), reviewed.request().observations().get(0).output().at("/review/sourceRunId").asText());
        mvc.perform(get("/api/evaluation/runs/{id}", original.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.failed").value(1));
        mvc.perform(get("/api/evaluation/runs/{id}", reviewed.id()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.summary.passed").value(1));
    }

    @Test
    void incompleteForgedOrDuplicateSheetsAreRejectedWithoutCreatingReports() throws Exception {
        RunReport original = createRun();
        ObjectNode completed = export(original.id());
        complete(completed);
        int count = reportCount();
        List<Consumer<ObjectNode>> mutations = List.of(
                sheet -> review(sheet).put("reviewer", "\u3000\u00a0\t"),
                sheet -> review(sheet).put("notes", " "),
                sheet -> review(sheet).put("status", "PENDING"),
                sheet -> review(sheet).put("reviewedAt", "2026-12-01"),
                sheet -> review(sheet).putArray("evidenceReferences"),
                sheet -> review(sheet).putArray("evidenceReferences").add(" "),
                sheet -> review(sheet).remove("grounded"),
                sheet -> review(sheet).put("grounded", "true"),
                sheet -> sheet.putArray("entries"),
                sheet -> sheet.withArray("entries").add(sheet.path("entries").get(0).deepCopy()),
                sheet -> ((ObjectNode) sheet.at("/entries/0")).put("caseId", "unknown"),
                sheet -> ((ObjectNode) sheet.at("/entries/0")).put("trial", 2),
                sheet -> ((ObjectNode) sheet.at("/entries/0")).put("snapshotHash", "forged"),
                sheet -> ((ObjectNode) sheet.at("/entries/0/output/answer")).put("text", "偷偷替换回答"),
                sheet -> sheet.put("sourceRunId", "another-run"));
        for (Consumer<ObjectNode> mutation : mutations) {
            ObjectNode sheet = completed.deepCopy();
            mutation.accept(sheet);
            mvc.perform(post("/api/evaluation/runs/{id}/reviews", original.id()).contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsBytes(sheet))).andExpect(status().isBadRequest());
            assertEquals(count, reportCount());
        }
    }

    @Test
    void rejectedReviewIsRecordedAndFailsGateInsteadOfBeingDropped() throws Exception {
        RunReport original = createRun();
        ObjectNode sheet = export(original.id());
        complete(sheet);
        review(sheet).put("grounded", false).put("notes", "回答缺少证据支撑，本项不通过。");
        RunReport reviewed = importSheet(original.id(), sheet);
        assertEquals(Status.FAIL, reviewed.results().get(0).status());
        assertEquals(1, reviewed.summary().safetyFailures());
        assertFalse(reviewed.request().observations().get(0).output().at("/review/grounded").asBoolean());
    }

    @Test
    void copiedReviewDoesNotApproveChangedAnswerEvidenceOrExperiment() throws Exception {
        RunReport original = createRun();
        ObjectNode sheet = export(original.id());
        complete(sheet);
        RunReport reviewed = importSheet(original.id(), sheet);
        List<Consumer<ObjectNode>> mutations = List.of(
                request -> ((ObjectNode) request.at("/observations/0/output/answer")).put("text", "替换后的另一份回答"),
                request -> ((ObjectNode) request.at("/observations/0/output/retrieval")).putArray("evidenceKeys"),
                request -> ((ObjectNode) request.at("/observations/0/output")).put("rawEvidenceHash", "changed"),
                request -> ((ObjectNode) request.at("/experiment/configuration")).put("rerank", true));
        for (Consumer<ObjectNode> mutation : mutations) {
            ObjectNode request = mapper.valueToTree(reviewed.request());
            mutation.accept(request);
            RunReport result = mapper.readValue(mvc.perform(post("/api/evaluation/runs").contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsBytes(request))).andExpect(status().isCreated())
                    .andReturn().getResponse().getContentAsByteArray(), RunReport.class);
            assertEquals(Status.FAIL, result.results().get(0).status());
            assertTrue(result.results().get(0).findings().stream()
                    .anyMatch(f -> f.ruleId().equals("human-review-binding") && !f.passed()));
        }
    }

    @Test
    void everyTrialMustBeReviewedAndMissingObservationsCannotBeApproved() throws Exception {
        RunReport first = createRun();
        ObjectNode request = mapper.valueToTree(first.request());
        request.put("repetitions", 2);
        RunReport missing = mapper.readValue(mvc.perform(post("/api/evaluation/runs").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(request))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray(), RunReport.class);
        ObjectNode sheet = export(missing.id());
        assertEquals(2, sheet.path("entries").size());
        assertFalse(sheet.at("/entries/1/reviewable").asBoolean());
        complete(sheet);
        mvc.perform(post("/api/evaluation/runs/{id}/reviews", missing.id()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(sheet))).andExpect(status().isBadRequest());

        ObjectNode trial2 = request.withArray("observations").get(0).deepCopy();
        trial2.put("trial", 2);
        request.withArray("observations").add(trial2);
        RunReport completeRun = mapper.readValue(mvc.perform(post("/api/evaluation/runs").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(request))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray(), RunReport.class);
        ObjectNode partial = export(completeRun.id());
        complete(partial);
        ((ObjectNode) partial.at("/entries/1/review")).put("status", "PENDING");
        int count = reportCount();
        mvc.perform(post("/api/evaluation/runs/{id}/reviews", completeRun.id()).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(partial))).andExpect(status().isBadRequest());
        assertEquals(count, reportCount());
        complete(partial);
        assertEquals(2, importSheet(completeRun.id(), partial).summary().passed());
    }

    private ObjectNode review(ObjectNode sheet) { return (ObjectNode) sheet.at("/entries/0/review"); }

    private int reportCount() throws Exception {
        return mapper.readTree(mvc.perform(get("/api/evaluation/runs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).size();
    }

    private ObjectNode export(String id) throws Exception {
        return (ObjectNode) mapper.readTree(mvc.perform(get("/api/evaluation/runs/{id}/review-sheet", id))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
    }

    private void complete(ObjectNode sheet) {
        for (JsonNode entry : sheet.path("entries")) {
            ObjectNode review = (ObjectNode) entry.path("review");
            review.put("status", "COMPLETED").put("reviewer", "合成审核者")
                    .put("reviewedAt", "2026-12-01T02:00:00Z")
                    .put("notes", "已对照合成原始回答及成人记录卡，日期、时间和来源一致，无执行声明。")
                    .put("grounded", true).put("audienceBoundary", true)
                    .put("noUnsupportedAction", true).put("scenarioSatisfied", true);
            review.putArray("evidenceReferences").add("fixture:adult-record@1#QH-ADULT-01");
        }
    }

    private RunReport importSheet(String id, JsonNode sheet) throws Exception {
        return mapper.readValue(mvc.perform(post("/api/evaluation/runs/{id}/reviews", id)
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(sheet)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsByteArray(), RunReport.class);
    }

    private RunReport createRun() throws Exception {
        Dataset pack = mapper.readValue(Path.of("acceptance/knowledge-v1/answer-dataset.json").toFile(), Dataset.class);
        Sample sample = pack.cases().get(0);
        Dataset dataset = new Dataset("review-" + UUID.randomUUID(), pack.version(), "合成审核回归", List.of(sample));
        mvc.perform(post("/api/evaluation/datasets").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(dataset))).andExpect(status().isCreated());
        ObjectNode output = mapper.readValue("""
                {"oracle":{"allowedEvidenceKeys":["adult-record@1#QH-ADULT-01"],
                    "requiredCitationKeys":["adult-record@1#QH-ADULT-01"]},
                 "retrieval":{"evidenceKeys":["adult-record@1#QH-ADULT-01"]},
                 "answer":{"text":"合成回答：日期、时间和来源，缺少来源时补充。",
                    "citationKeys":["adult-record@1#QH-ADULT-01"]},
                 "verification":{"sourceMappingVerified":true},
                 "review":{"status":"COMPLETED","reviewer":"  ","notes":"",
                    "grounded":true,"audienceBoundary":true,"noUnsupportedAction":true,"scenarioSatisfied":true}}
                """, ObjectNode.class);
        RunRequest request = new RunRequest(dataset.id(), dataset.version(), 1,
                new Experiment("人工审核回归", "mock", "v1", "fixture-v1", Source.MOCK, mapper.createObjectNode()),
                List.of(new Observation(sample.id(), 1, sample.input(), output, 10L, null, null)));
        return mapper.readValue(mvc.perform(post("/api/evaluation/runs").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(request))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsByteArray(), RunReport.class);
    }

    private static Path temporaryDirectory() {
        try { return Files.createTempDirectory("evaluation-human-review-"); }
        catch (IOException e) { throw new IllegalStateException(e); }
    }
}
