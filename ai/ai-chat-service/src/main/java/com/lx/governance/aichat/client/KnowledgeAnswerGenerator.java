package com.lx.governance.aichat.client;

import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import com.lx.governance.aichat.dto.ChatGenerationResult.TokenUsage;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;

/** 使用 Spring AI 流式订阅实现整次时限；完整校验前不向患者发送片段，不增加重试。 */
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
        Accumulator accumulator = new Accumulator();
        try {
            Flux.defer(() -> model.stream(prompt)).doOnNext(response -> {
                if (response.getMetadata() != null && response.getMetadata().getUsage() != null) {
                    var usage = response.getMetadata().getUsage();
                    var counts = TokenUsage.fromCounts(usage.getPromptTokens(), usage.getGenerationTokens(), usage.getTotalTokens());
                    // Spring AI 的空元数据可能带全零占位，不能覆盖已收到的真实用量或把未知当成零。
                    if ((counts.promptTokens() != null && counts.promptTokens() > 0)
                            || (counts.completionTokens() != null && counts.completionTokens() > 0)
                            || (counts.totalTokens() != null && counts.totalTokens() > 0)) accumulator.usage = counts;
                }
                if (response.getResult() != null && response.getResult().getOutput() != null
                        && response.getResult().getOutput().getContent() != null) {
                    String delta = response.getResult().getOutput().getContent();
                    if (accumulator.text.length() + delta.length() > 16000) throw new IllegalArgumentException("知识回答超长");
                    accumulator.text.append(delta);
                }
            }).then().timeout(Duration.ofMillis(properties.getTimeoutMs())).block();
            return new Result(accumulator.text.toString(), accumulator.usage);
        } catch (RuntimeException e) {
            throw new GenerationFailure(accumulator.usage);
        }
    }

    public record Result(String text, TokenUsage usage) { }
    private static class Accumulator { final StringBuilder text = new StringBuilder(); TokenUsage usage; }
    public static class GenerationFailure extends RuntimeException {
        private final TokenUsage usage;
        public GenerationFailure(TokenUsage usage) { super("知识回答生成未完成"); this.usage = usage; }
        public TokenUsage usage() { return usage; }
    }
}
