package com.health.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Step {
    private StepType type;
    private String content;
    private ActionDecision action;
    private LocalDateTime timestamp;

    public static Step thought(String thinking) {
        return Step.builder().type(StepType.THOUGHT).content(thinking).timestamp(LocalDateTime.now()).build();
    }

    public static Step action(ActionDecision action) {
        return Step.builder().type(StepType.ACTION).action(action).timestamp(LocalDateTime.now()).build();
    }

    public static Step observation(String result) {
        return Step.builder().type(StepType.OBSERVATION).content(result).timestamp(LocalDateTime.now()).build();
    }
}
