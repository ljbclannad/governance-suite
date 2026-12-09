package com.lx.governance.aichat.client;

import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import com.lx.governance.aichat.dto.ChatGenerationResult.TokenUsage;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Component
@RequiredArgsConstructor
public class KnowledgeAnswerGenerator {
    private final StreamingChatModel model;
    private final KnowledgeAnswerProperties properties;
    @Value("${spring.ai.openai.chat.options.model:deepseek-chat}")
    private String modelName = "deepseek-chat";

    public Result generate(String instruction, String input) {
        Prompt prompt = new Prompt(List.of(new SystemMessage(instruction), new UserMessage(input)),
                OpenAiChatOptions.builder().withModel(modelName).withTemperature(0.0)
                        .withMaxTokens(properties.getOutputTokens()).withStreamUsage(true).build());
        StringBuilder text = new StringBuilder();
        TokenUsage[] usage = new TokenUsage[1];
        try {
            Flux.defer(() -> model.stream(prompt)).doOnNext(res -> {
                if (res.getMetadata() != null && res.getMetadata().getUsage() != null) {
                    var u = res.getMetadata().getUsage();
                    var counts = TokenUsage.fromCounts(u.getPromptTokens(), u.getGenerationTokens(), u.getTotalTokens());
                    if ((counts.promptTokens() != null && counts.promptTokens() > 0)
                            || (counts.completionTokens() != null && counts.completionTokens() > 0)
                            || (counts.totalTokens() != null && counts.totalTokens() > 0)) usage[0] = counts;
                }
                if (res.getResult() != null && res.getResult().getOutput() != null
                        && res.getResult().getOutput().getContent() != null) {
                    String delta = res.getResult().getOutput().getContent();
                    if (text.length() + delta.length() > 16000) throw new IllegalArgumentException("知识回答超长");
                    text.append(delta);
                }
            }).then().timeout(Duration.ofMillis(properties.getTimeoutMs())).block();
            return new Result(text.toString(), usage[0]);
        } catch (RuntimeException e) { throw new GenerationFailure(usage[0]); }
    }

    public record Result(String text, TokenUsage usage) {}
    public static class GenerationFailure extends RuntimeException {
        private final TokenUsage usage;
        public GenerationFailure(TokenUsage usage) { super("知识回答生成未完成"); this.usage = usage; }
        public TokenUsage usage() { return usage; }
    }
}
