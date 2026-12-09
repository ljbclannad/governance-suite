package com.lx.governance.aichat.context;

import org.springframework.stereotype.Component;

import com.lx.governance.aichat.config.ContextBudgetProperties;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class PromptBudgetPolicy {

    private static final double SESSION_CONTEXT_RATIO = 0.4D;
    private static final double SHORT_TERM_MEMORY_RATIO = 0.35D;

    private final ContextBudgetProperties properties;
    private final DynamicBudgetStrategy dynamicBudgetStrategy;

    public BudgetAllocation resolve(String complexity) {
        return resolve(complexity, 0);
    }

    public BudgetAllocation resolve(String complexity, int userTokens) {
        var base = new DynamicBudgetStrategy.BaseBudgetConfig();
        base.setCoreProfileBudget(properties.getCoreProfileBudget());
        base.setRelevantMemoriesBudget(properties.getRelevantMemoriesBudget());
        base.setConversationHistoryBudget(properties.getConversationHistoryBudget());
        base.setExtendedProfileBudget(properties.getExtendedProfileBudget());

        BudgetAllocation alloc = dynamicBudgetStrategy.calculateBudget(complexity, base);
        alloc.setTotalBudget(properties.getTotalBudget());
        alloc.setUserMessageReserve(Math.max(properties.getUserMessageReserve(), userTokens));
        alloc.setSystemPromptBudget(Math.max(0, properties.getTotalBudget() - alloc.getUserMessageReserve()));
        alloc.setToolResultBudget(0);
        alloc.setProfileBudget(alloc.getCoreProfileBudget() + alloc.getExtendedProfileBudget());

        int contextEnv = Math.max(0, alloc.getSessionContextBudget());
        int sessionCtx = clampSplit(contextEnv, SESSION_CONTEXT_RATIO);
        alloc.setSessionContextBudget(sessionCtx);
        alloc.setConversationHistoryBudget(Math.max(0, contextEnv - sessionCtx));

        int memEnv = Math.max(0, alloc.getMemoryBudget());
        int shortMem = clampSplit(memEnv, SHORT_TERM_MEMORY_RATIO);
        alloc.setShortTermMemoryBudget(shortMem);
        alloc.setLongTermMemoryBudget(Math.max(0, memEnv - shortMem));
        return alloc;
    }

    private int clampSplit(int totalBudget, double ratio) {
        if (totalBudget <= 0) {
            return 0;
        }
        int split = (int) Math.round(totalBudget * ratio);
        return split <= 0 ? Math.min(1, totalBudget) : Math.min(split, totalBudget);
    }
}
