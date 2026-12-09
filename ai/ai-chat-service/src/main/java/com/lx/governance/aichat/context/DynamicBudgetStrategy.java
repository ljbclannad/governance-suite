package com.lx.governance.aichat.context;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class DynamicBudgetStrategy {

    public BudgetAllocation calculateBudget(String complexity, BaseBudgetConfig base) {
        String level = complexity == null ? "medium" : complexity.toLowerCase();
        double coreFactor = switch (level) {
            case "simple" -> 0.75;
            case "complex" -> 1.25;
            default -> 1.0;
        };
        double restFactor = switch (level) {
            case "simple" -> 0.5;
            case "complex" -> 1.5;
            default -> 1.0;
        };
        BudgetAllocation allocation = new BudgetAllocation();
        allocation.setCoreProfileBudget((int) (base.getCoreProfileBudget() * coreFactor));
        allocation.setMemoryBudget((int) (base.getRelevantMemoriesBudget() * restFactor));
        allocation.setSessionContextBudget((int) (base.getConversationHistoryBudget() * restFactor));
        allocation.setExtendedProfileBudget((int) (base.getExtendedProfileBudget() * restFactor));
        allocation.setTotalBudget(allocation.getCoreProfileBudget() + allocation.getMemoryBudget()
                + allocation.getSessionContextBudget() + allocation.getExtendedProfileBudget());
        log.info("动态预算分配 - complexity: {}, 核心画像: {}, 记忆: {}, 历史: {}, 扩展: {}, 总计: {}",
                level, allocation.getCoreProfileBudget(), allocation.getMemoryBudget(),
                allocation.getSessionContextBudget(), allocation.getExtendedProfileBudget(), allocation.getTotalBudget());
        return allocation;
    }

    @Data
    public static class BaseBudgetConfig {
        private int coreProfileBudget;
        private int relevantMemoriesBudget;
        private int conversationHistoryBudget;
        private int extendedProfileBudget;
    }
}
