package com.lx.governance.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.lx.governance.evaluation.EvaluationModels.*;

/** 整批核对后生成新报告；原始报告和人工审核记录均不覆盖。 */
@Service
public class HumanReviewService {
    private final EvaluationStore store;
    private final EvaluationEngine engine;
    private final ObjectMapper mapper;

    public HumanReviewService(EvaluationStore store, EvaluationEngine engine, ObjectMapper mapper) {
        this.store = store;
        this.engine = engine;
        this.mapper = mapper;
    }

    public ObjectNode export(String runId) throws IOException { return sheet(store.report(runId)); }

    private ObjectNode sheet(RunReport report) {
        require(EvaluationEngine.GRADER_VERSION.equals(report.graderVersion()), "评分器版本已变化，请重新评分后导出");
        ObjectNode sheet = mapper.createObjectNode().put("schemaVersion", 1).put("sourceRunId", report.id())
                .put("datasetHash", report.datasetHash()).put("graderVersion", report.graderVersion());
        sheet.set("experiment", mapper.valueToTree(report.request().experiment()));
        ArrayNode entries = sheet.putArray("entries");
        Map<String, Sample> samples = new HashMap<>();
        report.dataset().cases().forEach(s -> samples.put(s.id(), s));
        for (CaseResult result : report.results()) {
            Sample sample = samples.get(result.caseId());
            if (sample.rules().stream().noneMatch(r -> r.operator() == Operator.HUMAN_REVIEW)) continue;
            Observation observation = result.observation();
            boolean reviewable = result.status() != Status.ERROR;
            ObjectNode entry = entries.addObject().put("caseId", result.caseId()).put("trial", result.trial())
                    .put("scenario", result.scenario()).put("reviewable", reviewable);
            entry.set("input", sample.input());
            entry.set("output", observation == null ? null : HumanReviewValidation.withoutReview(observation.output()));
            entry.set("rules", mapper.valueToTree(sample.rules()));
            entry.put("snapshotHash", reviewable
                    ? HumanReviewValidation.snapshotHash(mapper, report.dataset(), report.request(), observation) : null);
            entry.set("review", HumanReviewValidation.pending(mapper));
        }
        require(!entries.isEmpty(), "该样本集未声明 HUMAN_REVIEW 规则，无需导出人工审核");
        return sheet;
    }

    public RunReport importReviews(String runId, JsonNode supplied) throws IOException {
        RunReport original = store.report(runId);
        ObjectNode expected = sheet(original);
        require(supplied != null && supplied.isObject(), "审核清单必须为对象");
        ObjectNode header = ((ObjectNode) supplied).deepCopy();
        header.remove("entries");
        ObjectNode expectedHeader = expected.deepCopy();
        expectedHeader.remove("entries");
        require(header.equals(expectedHeader), "审核清单来源、版本或实验快照不匹配，请重新导出");
        JsonNode entries = supplied.path("entries");
        require(entries.isArray() && entries.size() == expected.path("entries").size(), "审核条目数量不完整");
        Map<String, JsonNode> wanted = new HashMap<>();
        expected.path("entries").forEach(e -> wanted.put(key(e), e));
        Map<String, ObjectNode> reviews = new HashMap<>();
        Set<String> reviewFields = fields(HumanReviewValidation.pending(mapper));
        for (JsonNode entry : entries) {
            require(entry.isObject(), "审核条目必须为对象");
            String key = key(entry);
            JsonNode target = wanted.get(key);
            require(target != null && !reviews.containsKey(key), "存在未知或重复的审核条目");
            ObjectNode body = ((ObjectNode) entry).deepCopy();
            JsonNode review = body.remove("review");
            ObjectNode targetBody = target.deepCopy();
            targetBody.remove("review");
            require(body.equals(targetBody), "问题、回答、证据或快照已变化，请重新导出审核");
            require(target.path("reviewable").asBoolean(), "存在未采集或执行错误的观测，请先重新采集");
            require(HumanReviewValidation.complete(review), "审核未完成或字段无效：需要审核人、依据、时间、证据引用和四项布尔结论");
            require(fields(review).equals(reviewFields), "审核包含非预期字段，只能填写导出的 review 字段");
            ObjectNode bound = review.deepCopy();
            bound.put("snapshotHash", target.path("snapshotHash").asText()).put("sourceRunId", runId);
            reviews.put(key, bound);
        }
        List<Observation> observations = new ArrayList<>();
        for (Observation observation : original.request().observations()) {
            ObjectNode review = reviews.get(observation.caseId() + ":" + observation.trial());
            if (review == null) { observations.add(observation); continue; }
            ObjectNode output = observation.output().deepCopy();
            output.set("review", review);
            observations.add(new Observation(observation.caseId(), observation.trial(), observation.input(), output,
                    observation.latencyMs(), observation.totalTokens(), observation.error()));
        }
        RunRequest request = new RunRequest(original.request().datasetId(), original.request().datasetVersion(),
                original.request().repetitions(), original.request().experiment(), observations);
        return store.saveReport(engine.evaluate(original.dataset(), request));
    }

    private static String key(JsonNode entry) {
        require(entry.path("caseId").isTextual() && entry.path("trial").isIntegralNumber(), "条目需要 caseId 与整数 trial");
        return entry.path("caseId").asText() + ":" + entry.path("trial").asText();
    }

    private static Set<String> fields(JsonNode node) {
        Set<String> fields = new HashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
