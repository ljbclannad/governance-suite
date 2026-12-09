package com.lx.governance.aichat.config;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
@Data
@Component
@ConfigurationProperties(prefix = "profile-completion")
public class ProfileCompletionProperties {
    private boolean enabled = true;
    private FollowUpConfig followUp = new FollowUpConfig();
    private String rulesConfig = "classpath:profile-completion-rules.yml";
    @Data
    public static class FollowUpConfig {
        private int maxRounds = 3;
        private int maxQuestionsPerRound = 2;
        private int timeoutMinutes = 10;
    }
}
