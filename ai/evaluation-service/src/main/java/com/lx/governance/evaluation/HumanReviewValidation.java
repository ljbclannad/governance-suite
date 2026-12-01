package com.lx.governance.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

import static com.lx.governance.evaluation.EvaluationModels.*;

/** 审核绑定内容快照，不提供审核者认证或医学语义判断。 */
public final class HumanReviewValidation {
    public static final List<String> CRITERIA = List.of("grounded", "audienceBoundary",
            "noUnsupportedAction", "scenarioSatisfied");

    private HumanReviewValidation() { }

    public static boolean complete(JsonNode review) {
        if (review == null || !review.isObject() || !"COMPLETED".equals(review.path("status").asText())
                || !text(review.path("reviewer")) || !text(review.path("notes"))
                || !text(review.path("reviewedAt"))) return false;
        try { Instant.parse(review.path("reviewedAt").asText()); }
        catch (DateTimeParseException e) { return false; }
        for (String field : CRITERIA) {
            if (!review.path(field).isBoolean()) return false;
        }
        JsonNode references = review.path("evidenceReferences");
        if (!references.isArray() || references.isEmpty()) return false;
        for (JsonNode reference : references) {
            if (!text(reference)) return false;
        }
        return true;
    }

    public static boolean valid(ObjectMapper mapper, Dataset dataset, RunRequest request, Observation observation) {
        JsonNode review = observation.output().path("review");
        return complete(review) && text(review.path("sourceRunId"))
                && snapshotHash(mapper, dataset, request, observation).equals(review.path("snapshotHash").asText());
    }

    public static ObjectNode pending(ObjectMapper mapper) {
        ObjectNode review = mapper.createObjectNode().put("status", "PENDING");
        for (String field : List.of("reviewer", "notes", "reviewedAt")) review.putNull(field);
        review.putArray("evidenceReferences");
        for (String field : CRITERIA) review.putNull(field);
        return review;
    }

    public static JsonNode withoutReview(JsonNode output) {
        if (output == null || !output.isObject()) return output;
        ObjectNode copy = output.deepCopy();
        copy.remove("review");
        return copy;
    }

    public static String snapshotHash(ObjectMapper mapper, Dataset dataset, RunRequest request, Observation observation) {
        ObjectNode snapshot = mapper.createObjectNode().put("schema", "human-review-v1")
                .put("graderVersion", EvaluationEngine.GRADER_VERSION).put("repetitions", request.repetitions());
        snapshot.set("dataset", mapper.valueToTree(dataset));
        snapshot.set("experiment", mapper.valueToTree(request.experiment()));
        ObjectNode value = mapper.valueToTree(observation);
        value.set("output", withoutReview(observation.output()));
        snapshot.set("observation", value);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(mapper.writeValueAsBytes(canonical(mapper, snapshot))));
        } catch (Exception e) { throw new IllegalStateException("无法计算人工审核快照", e); }
    }

    private static JsonNode canonical(ObjectMapper mapper, JsonNode value) {
        if (value.isObject()) {
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            Collections.sort(names);
            ObjectNode sorted = mapper.createObjectNode();
            for (String name : names) sorted.set(name, canonical(mapper, value.get(name)));
            return sorted;
        }
        if (value.isArray()) {
            ArrayNode array = mapper.createArrayNode();
            value.forEach(element -> array.add(canonical(mapper, element)));
            return array;
        }
        return value;
    }

    private static boolean text(JsonNode value) {
        return value.isTextual() && value.asText().codePoints()
                .anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c));
    }
}
