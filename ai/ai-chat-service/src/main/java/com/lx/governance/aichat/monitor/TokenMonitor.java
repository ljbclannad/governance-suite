package com.lx.governance.aichat.monitor;

import com.lx.governance.aichat.config.ContextBudgetProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class TokenMonitor {

    @Autowired
    private ContextBudgetProperties properties;

    public void recordTokenUsage(TokenUsageMetrics metrics) {
        int budget = properties.getTotalBudget() - properties.getUserMessageReserve();
        metrics.setOverBudget(metrics.getSystemPromptTokens() > budget);
        int promptThreshold = properties.getAlert().getPromptTokensThreshold();
        if (properties.getAlert().isEnabled()) {
            metrics.setShouldAlert(metrics.getPromptTokens() > promptThreshold);
        }
        log.info("Token 使用详情 - customerId: {}, conversationId: {}, 核心画像: {}, 记忆: {}, 对话: {}, 扩展: {}, "
                        + "系统提示词总计: {}, API返回: prompt={}, completion={}, total={}, 上下文构建: {}ms, API响应: {}ms",
                metrics.getCustomerId(), metrics.getConversationId(), metrics.getCoreProfileTokens(),
                metrics.getMemoriesTokens(), metrics.getConversationTokens(), metrics.getExtendedProfileTokens(),
                metrics.getSystemPromptTokens(), metrics.getPromptTokens(), metrics.getCompletionTokens(),
                metrics.getTotalTokens(), metrics.getContextBuildTime(), metrics.getApiResponseTime());
        if (metrics.isShouldAlert()) {
            log.warn("⚠️ Token 使用超过告警阈值 - customerId: {}, prompt_tokens: {} (阈值: {}), 建议检查上下文配置或优化内容",
                    metrics.getCustomerId(), metrics.getPromptTokens(), promptThreshold);
        }
    }
}
