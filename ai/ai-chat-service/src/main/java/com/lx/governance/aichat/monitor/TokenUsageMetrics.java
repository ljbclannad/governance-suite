package com.lx.governance.aichat.monitor;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class TokenUsageMetrics {
    private String customerId;
    private String conversationId;
    private LocalDateTime timestamp;
    private int coreProfileTokens;
    private int memoriesTokens;
    private int conversationTokens;
    private int extendedProfileTokens;
    private int systemPromptTokens;
    private int promptTokens;
    private int completionTokens;
    private int totalTokens;
    private long contextBuildTime;
    private long apiResponseTime;
    private boolean overBudget;
    private boolean shouldAlert;
}
