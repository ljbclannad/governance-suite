package com.lx.governance.aichat.stream;

import com.lx.governance.aichat.dto.StreamEvent;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.concurrent.atomic.AtomicReference;

@Slf4j
public class StreamResponseAccumulator {

    public enum CompletionState { STREAMING, COMPLETED, INTERRUPTED, FAILED }

    private final StringBuilder contentBuilder = new StringBuilder();
    private final AtomicReference<String> conversationIdRef = new AtomicReference<>();
    private final AtomicReference<StreamEvent.TokenUsage> tokenUsageRef = new AtomicReference<>();
    @Getter private volatile boolean completed = false;
    private volatile boolean hasError = false;
    @Getter private volatile String errorMessage;
    @Getter private volatile CompletionState completionState = CompletionState.STREAMING;
    @Getter private volatile String terminalReason;

    public void accumulate(StreamEvent event) {
        switch (event.getType()) {
            case START -> conversationIdRef.set(event.getConversationId());
            case CONTENT -> {
                if (event.getContent() != null) contentBuilder.append(event.getContent());
            }
            case DONE -> {
                completed = true;
                completionState = CompletionState.COMPLETED;
                terminalReason = "completed";
                if (event.getTokenUsage() != null) tokenUsageRef.set(event.getTokenUsage());
            }
            case ERROR -> {
                hasError = true;
                errorMessage = event.getError();
                completionState = CompletionState.FAILED;
                terminalReason = event.getError();
                log.error("流式响应错误: {}", event.getError());
            }
            case STATUS -> {}
        }
    }

    public String getFullContent() { return contentBuilder.toString(); }
    public String getConversationId() { return conversationIdRef.get(); }
    public StreamEvent.TokenUsage getTokenUsage() { return tokenUsageRef.get(); }
    public boolean hasError() { return hasError; }

    public void markInterrupted(String reason) {
        if (completionState == CompletionState.COMPLETED || completionState == CompletionState.FAILED) return;
        completionState = CompletionState.INTERRUPTED;
        terminalReason = reason;
    }

    public void markFailed(String reason) {
        if (completionState == CompletionState.COMPLETED || completionState == CompletionState.FAILED) return;
        hasError = true;
        errorMessage = reason;
        completionState = CompletionState.FAILED;
        terminalReason = reason;
    }

    public void reset() {
        contentBuilder.setLength(0);
        conversationIdRef.set(null);
        tokenUsageRef.set(null);
        completed = false;
        hasError = false;
        errorMessage = null;
        completionState = CompletionState.STREAMING;
        terminalReason = null;
    }
}
