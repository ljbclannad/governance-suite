package com.health.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentResult {
    private String sessionId, finalAnswer, errorMessage;
    private ResultStatus status;
    private StructuredFinalAnswer structuredFinalAnswer;
    private PendingTask pendingTask;
    private List<Step> executionHistory;
    private Integer totalSteps;

    public static AgentResult success(String sessionId, StructuredFinalAnswer answer, List<Step> history, int steps) {
        return build(sessionId, ResultStatus.SUCCESS, answer, null, null, history, steps);
    }

    public static AgentResult pendingApproval(String sessionId, PendingTask task, List<Step> history, int steps) {
        return build(sessionId, ResultStatus.PENDING_APPROVAL, null, task, null, history, steps);
    }

    public static AgentResult error(String sessionId, String errorMessage, List<Step> history, int steps) {
        return error(sessionId, errorMessage, null, history, steps);
    }

    public static AgentResult error(String sessionId, String errorMessage, StructuredFinalAnswer answer, List<Step> history, int steps) {
        return build(sessionId, ResultStatus.ERROR, answer, null, errorMessage, history, steps);
    }

    public static AgentResult maxStepsReached(String sessionId, List<Step> history, int maxSteps) {
        return maxStepsReached(sessionId, null, history, maxSteps);
    }

    public static AgentResult maxStepsReached(String sessionId, StructuredFinalAnswer answer, List<Step> history, int maxSteps) {
        return build(sessionId, ResultStatus.MAX_STEPS, answer, null, "达到最大步数限制: " + maxSteps, history, maxSteps);
    }

    private static AgentResult build(String sessionId, ResultStatus status, StructuredFinalAnswer answer,
                                     PendingTask task, String errorMessage, List<Step> history, int steps) {
        return AgentResult.builder()
                .sessionId(sessionId).status(status).errorMessage(errorMessage).pendingTask(task)
                .finalAnswer(answer != null ? answer.toTextSummary() : null)
                .structuredFinalAnswer(answer).executionHistory(history).totalSteps(steps).build();
    }
}
