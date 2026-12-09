package com.lx.governance.aichat.config;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
@Data
@Component
@ConfigurationProperties(prefix = "ai.context")
public class ContextBudgetProperties {
    private int totalBudget = 8192;
    private int userMessageReserve = 1024;
    private int coreProfileBudget = 1200;
    private int relevantMemoriesBudget = 3000;
    private int conversationHistoryBudget = 2000;
    private int extendedProfileBudget = 600;
    private MemoryConfig memory = new MemoryConfig();
    private ConversationConfig conversation = new ConversationConfig();
    private AlertConfig alert = new AlertConfig();
    @Data
    public static class MemoryConfig {
        private int maxCount = 10;
        private double similarityThreshold = 0.7;
        private int shortTermDays = 3;
        private int midTermDays = 30;
        private boolean enableDeduplication = true;
        private RewriteConfig rewrite = new RewriteConfig();
    }
    @Data
    public static class RewriteConfig {
        private boolean enabled = true;
        private boolean complexOnly = false;
        private boolean contextualSignalsEnabled = true;
        private int shortMessageThreshold = 18;
        private double temperature = 0.0;
        private int maxTokens = 64;
        private int maxQueryLength = 80;
    }
    @Data
    public static class ConversationConfig {
        private int maxRounds = 5;
        private boolean enabled = true;
    }
    @Data
    public static class AlertConfig {
        private boolean enabled = true;
        private int promptTokensThreshold = 6000;
        private int totalTokensThreshold = 28000;
    }
}
