package com.lx.governance.aichat.context;

import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.exception.ConversationException;
import com.lx.governance.aichat.exception.ErrorCode;
import java.util.List;
import java.util.function.IntConsumer;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ContextBudgetManager {
    private final PromptBudgetPolicy promptBudgetPolicy;
    private final PromptSectionSupport support;

    @Getter private int lastCoreProfileTokens;
    @Getter private int lastSessionContextTokens;
    @Getter private int lastMemoriesTokens;
    @Getter private int lastConversationTokens;
    @Getter private int lastExtendedProfileTokens;
    @Getter private int lastTotalTokens;

    public String buildBudgetedSystemPrompt(UserProfileDTO profile, SessionContext ctx, List<MemoryItemDTO> memories,
            String customerId, String conversationId, String userQuestion) {
        return buildPrompt(profile, ctx, memories, null, customerId, conversationId, userQuestion);
    }

    public String buildBudgetedSystemPrompt(UserProfileDTO profile, SessionContext ctx, LayeredMemories layeredMemories,
            String customerId, String conversationId, String userQuestion) {
        return buildPrompt(profile, ctx, null, layeredMemories, customerId, conversationId, userQuestion);
    }

    private String buildPrompt(UserProfileDTO profile, SessionContext ctx, List<MemoryItemDTO> memories,
            LayeredMemories layered, String customerId, String conversationId, String userQuestion) {
        long startTime = System.currentTimeMillis();
        lastCoreProfileTokens = lastSessionContextTokens = lastMemoriesTokens = lastConversationTokens = lastExtendedProfileTokens = lastTotalTokens = 0;
        String opening = "你是一个专业的健康顾问助手。请根据以下用户信息提供个性化的健康建议。\n\n";
        String closing = "\n请基于以上信息，提供专业、个性化的健康建议。";
        BudgetAllocation alloc = promptBudgetPolicy.resolve(ctx != null && ctx.getComplexity() != null ? ctx.getComplexity() : "medium",
                PromptTokenBudget.estimate(userQuestion));
        int rem = alloc.getSystemPromptBudget() - PromptTokenBudget.estimate(opening) - PromptTokenBudget.estimate(closing);
        if (rem < 0) throw new ConversationException(ErrorCode.MESSAGE_TOO_LONG, "消息内容超过本轮预算，请分段发送");

        StringBuilder prompt = new StringBuilder(opening);
        String coreRaw = support.extractCoreProfile(profile);
        String core = coreRaw.isBlank() ? "" : (support.estimateTokens(coreRaw) <= alloc.getCoreProfileBudget()
                ? coreRaw : support.compressText(coreRaw, alloc.getCoreProfileBudget()));
        rem = appendSection(prompt, "## 用户核心信息", core, rem, t -> lastCoreProfileTokens = t);
        if (ctx != null && rem > 0 && !support.formatSessionContext(ctx).isBlank() && Math.min(alloc.getSessionContextBudget(), rem) > 0) {
            rem = appendSection(prompt, "## 会话上下文",
                    support.buildPrioritizedSessionContext(ctx, Math.min(alloc.getSessionContextBudget(), rem)),
                    rem, t -> lastSessionContextTokens = t);
        }
        if (layered != null && rem > 0) {
            rem = appendSection(prompt, "## 短期记忆", support.formatShortTermMemories(layered.getShortTermMemories(),
                    Math.min(alloc.getShortTermMemoryBudget(), rem)), rem, t -> lastMemoriesTokens += t);
            if (rem > 0) {
                rem = appendSection(prompt, "## 长期记忆", support.selectRelevantMemories(layered.getLongTermMemories(),
                        Math.min(alloc.getLongTermMemoryBudget(), rem)), rem, t -> lastMemoriesTokens += t);
            }
        } else if (layered == null && rem > 0) {
            rem = appendSection(prompt, "## 相关历史记忆", support.selectRelevantMemories(memories,
                    Math.min(alloc.getLongTermMemoryBudget(), rem)), rem, t -> lastMemoriesTokens += t);
        }
        if (rem > 0) {
            rem = appendSection(prompt, "## 对话历史", support.buildConversationHistory(customerId, conversationId,
                    Math.min(alloc.getConversationHistoryBudget(), rem)), rem, t -> lastConversationTokens = t);
        }
        if (rem > 0) {
            rem = appendSection(prompt, "## 补充信息", support.extractExtendedProfile(profile, userQuestion,
                    Math.min(alloc.getExtendedProfileBudget(), rem)), rem, t -> lastExtendedProfileTokens = t);
        }
        prompt.append(closing);
        lastTotalTokens = PromptTokenBudget.estimate(prompt.toString());
        log.info("上下文构建完成 - usedTokens: {}/{}, totalBudget: {}, userMessageReserve: {}, remainingBudget: {}, 耗时: {}ms",
                lastTotalTokens, alloc.getSystemPromptBudget(), alloc.getTotalBudget(), alloc.getUserMessageReserve(),
                rem, System.currentTimeMillis() - startTime);
        return prompt.toString();
    }

    private int appendSection(StringBuilder prompt, String title, String rawContent, int remaining, IntConsumer recorder) {
        if (rawContent == null || rawContent.isBlank() || remaining <= 0) return remaining;
        String heading = title + "\n";
        int overhead = PromptTokenBudget.estimate(heading) + PromptTokenBudget.estimate("\n");
        String content = PromptTokenBudget.fit(rawContent, remaining - overhead);
        if (content.isBlank()) return remaining;
        int used = PromptTokenBudget.estimate(content);
        prompt.append(heading).append(content).append("\n");
        recorder.accept(used);
        return remaining - overhead - used;
    }
}
