package com.lx.governance.aichat.client;

import com.lx.governance.aichat.config.KnowledgeAnswerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class KnowledgeAnswerGeneratorTest {
    @Test void totalDeadlineCancelsEvenWhenPartialTokensKeepArriving() {
        StreamingChatModel model = mock(StreamingChatModel.class);
        var properties = new KnowledgeAnswerProperties(); properties.setTimeoutMs(120);
        AtomicBoolean cancelled = new AtomicBoolean();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.interval(Duration.ofMillis(10))
                .map(n -> response("partial", false)).doOnCancel(() -> cancelled.set(true)));
        var generator = new KnowledgeAnswerGenerator(model, properties);
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(KnowledgeAnswerGenerator.GenerationFailure.class,
                () -> generator.generate("固定约束", "合成证据")));
        assertTrue(cancelled.get());
        verify(model, times(1)).stream(any(Prompt.class));
    }

    @Test void aggregatesCompleteJsonAndActualUsage() {
        StreamingChatModel model = mock(StreamingChatModel.class);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("{", false), response("}", true), response("", false)));
        var result = new KnowledgeAnswerGenerator(model, new KnowledgeAnswerProperties()).generate("约束", "证据");
        assertEquals("{}", result.text());
        assertEquals(15, result.usage().totalTokens());
    }

    @Test void missingUsageRemainsUnknown() {
        StreamingChatModel model = mock(StreamingChatModel.class);
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("{}", false)));
        assertNull(new KnowledgeAnswerGenerator(model, new KnowledgeAnswerProperties()).generate("约束", "证据").usage());
    }

    @Test void upstreamFailureAndExcessiveOutputCancelWithoutRetry() {
        StreamingChatModel model = mock(StreamingChatModel.class);
        var generator = new KnowledgeAnswerGenerator(model, new KnowledgeAnswerProperties());
        when(model.stream(any(Prompt.class))).thenReturn(Flux.error(new IllegalStateException("不可公开的依赖响应")));
        assertEquals("知识回答生成未完成", assertThrows(KnowledgeAnswerGenerator.GenerationFailure.class,
                () -> generator.generate("约束", "证据")).getMessage());
        AtomicBoolean cancelled = new AtomicBoolean();
        when(model.stream(any(Prompt.class))).thenReturn(Flux.just(response("x".repeat(16001), false))
                .concatWith(Flux.never()).doOnCancel(() -> cancelled.set(true)));
        assertThrows(KnowledgeAnswerGenerator.GenerationFailure.class, () -> generator.generate("约束", "证据"));
        assertTrue(cancelled.get());
        verify(model, times(2)).stream(any(Prompt.class));
    }

    private ChatResponse response(String content, boolean usage) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), usage
                ? ChatResponseMetadata.builder().withUsage(new MessageAggregator.DefaultUsage(10, 5, 15)).build()
                : ChatResponseMetadata.builder().build());
    }
}
