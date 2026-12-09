package com.lx.governance.aichat.context;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.dto.ConversationMessage;
import com.lx.governance.aichat.entity.AiChatHistory;
import com.lx.governance.aichat.mapper.AiChatHistoryMapper;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ConversationHistoryManager {
    private final ContextBudgetProperties properties;
    private final AiChatHistoryMapper chatHistoryMapper;

    public List<ConversationMessage> getRecentHistory(String customerId, String conversationId, int maxRounds) {
        try {
            List<AiChatHistory> list = chatHistoryMapper.selectList(new LambdaQueryWrapper<AiChatHistory>()
                    .eq(AiChatHistory::getCustomerId, customerId).eq(AiChatHistory::getConversationId, conversationId)
                    .eq(AiChatHistory::getIsDeleted, 0).orderByDesc(AiChatHistory::getCreateTime).last("LIMIT " + (maxRounds * 2)));
            if (list.isEmpty()) return new ArrayList<>();
            List<ConversationMessage> msgs = new ArrayList<>(list.size() * 2);
            for (int i = list.size() - 1; i >= 0; i--) {
                AiChatHistory h = list.get(i);
                msgs.add(ConversationMessage.builder().role(ConversationMessage.Role.USER).content(h.getUserMessage()).timestamp(h.getCreateTime()).build());
                msgs.add(ConversationMessage.builder().role(ConversationMessage.Role.ASSISTANT).content(h.getAiResponse()).timestamp(h.getCreateTime()).build());
            }
            return msgs;
        } catch (Exception e) {
            log.error("获取对话历史失败 - customerId: {}, conversationId: {}", customerId, conversationId, e);
            return new ArrayList<>();
        }
    }

    public String formatHistory(List<ConversationMessage> history, int budget) {
        if (history == null || history.isEmpty()) return "";
        StringBuilder selected = new StringBuilder();
        int remaining = budget;
        for (int i = history.size() - 1; i >= 0 && remaining > 0; i--) {
            ConversationMessage latest = history.get(i);
            String answer = roleName(latest.getRole()) + ": " + latest.getContent() + "\n";
            String question = (latest.getRole() == ConversationMessage.Role.ASSISTANT && i > 0
                    && history.get(i - 1).getRole() == ConversationMessage.Role.USER) ? "用户: " + history.get(--i).getContent() + "\n" : "";
            String turn = question + answer;
            int cost = PromptTokenBudget.estimate(turn);
            if (cost <= remaining) { selected.insert(0, turn); remaining -= cost; continue; }
            if (selected.isEmpty()) {
                String fittedQ = PromptTokenBudget.fit(question, remaining);
                selected.append(fittedQ).append(PromptTokenBudget.fit(answer, remaining - PromptTokenBudget.estimate(fittedQ)));
            }
            break;
        }
        return selected.toString();
    }

    public String selectConversationHistory(List<ConversationMessage> messages, int budget) {
        if (messages == null || messages.isEmpty()) return "";
        LocalDateTime now = LocalDateTime.now();
        int shortDays = properties.getMemory().getShortTermDays(), midDays = properties.getMemory().getMidTermDays();
        List<ConversationMessage> shortTerm = new ArrayList<>(), midTerm = new ArrayList<>(), longTerm = new ArrayList<>();
        for (ConversationMessage msg : messages) {
            long days = Duration.between(msg.getTimestamp(), now).toDays();
            (days <= shortDays ? shortTerm : days <= midDays ? midTerm : longTerm).add(msg);
        }
        List<ConversationMessage> selected = new ArrayList<>();
        int used = appendWithinBudget(shortTerm, selected, 0, budget);
        if (used < budget) {
            List<ConversationMessage> sampled = new ArrayList<>();
            for (int i = 0; i < midTerm.size(); i += 2) sampled.add(midTerm.get(i));
            used = appendWithinBudget(sampled, selected, used, budget);
        }
        if (used < budget && !longTerm.isEmpty()) {
            String summary = String.format("共 %d 条历史消息，时间范围：%s 至 %s", longTerm.size(),
                    longTerm.get(0).getTimestamp().toLocalDate(), longTerm.get(longTerm.size() - 1).getTimestamp().toLocalDate());
            int tokens = estimateTokens(summary);
            if (used + tokens <= budget) {
                selected.add(ConversationMessage.builder().role(ConversationMessage.Role.ASSISTANT)
                        .content("[历史摘要] " + summary).timestamp(longTerm.get(0).getTimestamp()).tokenCount(tokens).build());
            }
        }
        return formatMessages(selected);
    }

    private int appendWithinBudget(List<ConversationMessage> src, List<ConversationMessage> target, int used, int budget) {
        for (ConversationMessage msg : src) {
            int tokens = estimateTokens(msg.getContent());
            if (used + tokens > budget) break;
            target.add(msg);
            used += tokens;
        }
        return used;
    }

    public String formatMessages(List<ConversationMessage> messages) {
        if (messages == null || messages.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (ConversationMessage msg : messages) sb.append(roleName(msg.getRole())).append(": ").append(msg.getContent()).append("\n");
        return sb.toString();
    }

    private static String roleName(ConversationMessage.Role role) { return role == ConversationMessage.Role.USER ? "用户" : "助手"; }

    private static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int zh = 0, words = 0;
        boolean inWord = false;
        for (char c : text.toCharArray()) {
            if (c >= 0x4E00 && c <= 0x9FA5) zh++;
            else if (Character.isLetterOrDigit(c)) { if (!inWord) { words++; inWord = true; } }
            else inWord = false;
        }
        return zh + (int) (words * 1.3);
    }
}
