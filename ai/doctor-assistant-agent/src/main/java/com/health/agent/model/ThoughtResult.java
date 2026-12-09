package com.health.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ThoughtResult {
    private String thinking, finalAnswer;
    private boolean finished;
    private StructuredFinalAnswer structuredFinalAnswer;
    private ActionDecision action;

    public static ThoughtResult finished(String thinking, StructuredFinalAnswer answer) {
        return ThoughtResult.builder()
                .thinking(thinking)
                .finished(true)
                .finalAnswer(answer != null ? answer.toTextSummary() : null)
                .structuredFinalAnswer(answer)
                .build();
    }

    public static ThoughtResult continueWith(String thinking, ActionDecision action) {
        return ThoughtResult.builder().thinking(thinking).finished(false).action(action).build();
    }
}
