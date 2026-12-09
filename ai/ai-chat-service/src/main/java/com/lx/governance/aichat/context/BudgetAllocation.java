package com.lx.governance.aichat.context;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BudgetAllocation {
    private int coreProfileBudget;
    private int sessionContextBudget;
    private int memoryBudget;
    private int shortTermMemoryBudget;
    private int longTermMemoryBudget;
    private int conversationHistoryBudget;
    private int extendedProfileBudget;
    private int profileBudget;
    private int userMessageReserve;
    private int systemPromptBudget;
    private int toolResultBudget;
    private int totalBudget;
    private int actualUsage;
    private boolean needsCompression;
}
