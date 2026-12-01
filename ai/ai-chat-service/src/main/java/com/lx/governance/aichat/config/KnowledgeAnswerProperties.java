package com.lx.governance.aichat.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/** 患者知识回答独立预算，包含固定指令、历史、问题、证据及输出预留。 */
@Data
@Component
@Validated
@ConfigurationProperties(prefix = "ai-chat.kb.generation")
public class KnowledgeAnswerProperties {
    @Min(100) @Max(60000) private long timeoutMs = 15000;
    @Min(2048) @Max(32000) private int totalTokens = 8192;
    @Min(128) @Max(4096) private int outputTokens = 1024;
    @Min(0) @Max(2000) private int historyTokens = 700;
    @Min(256) @Max(16000) private int evidenceTokens = 4500;
    @Min(1) @Max(8) private int maxEvidence = 4;
}
