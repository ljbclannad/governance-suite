package com.lx.governance.aichat.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.lx.governance.aichat.dto.ConversationHistoryMessageDTO;
import com.lx.governance.aichat.dto.ConversationHistoryResponseDTO;
import com.lx.governance.aichat.dto.ConversationMessage;
import com.lx.governance.aichat.dto.ConversationSummaryDTO;
import com.lx.governance.aichat.entity.AiChatHistory;
import com.lx.governance.aichat.mapper.AiChatHistoryMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
@RequiredArgsConstructor
public class ChatHistoryService {
    private final AiChatHistoryMapper chatHistoryMapper;

    public List<ConversationSummaryDTO> listConversations(String customerId, int page, int size) {
        requireNotBlank(customerId, "customerId cannot be blank");
        if (page < 0) throw new IllegalArgumentException("page must be greater than or equal to 0");
        if (size <= 0 || size > 100) throw new IllegalArgumentException("size must be between 1 and 100");
        List<AiChatHistory> rows = chatHistoryMapper.selectList(new LambdaQueryWrapper<AiChatHistory>()
                .eq(AiChatHistory::getCustomerId, customerId).apply("BINARY customer_id = BINARY {0}", customerId)
                .eq(AiChatHistory::getIsDeleted, 0).isNotNull(AiChatHistory::getConversationId)
                .orderByDesc(AiChatHistory::getCreateTime).orderByDesc(AiChatHistory::getId));
        Map<String, ConversationSummaryDTO> grouped = new LinkedHashMap<>();
        for (AiChatHistory row : rows) {
            String convId = row.getConversationId();
            if (convId == null || convId.isBlank()) continue;
            grouped.compute(convId, (k, cur) -> {
                if (cur == null) {
                    return ConversationSummaryDTO.builder().conversationId(convId).customerId(row.getCustomerId())
                            .latestUserMessage(row.getUserMessage()).latestAiResponse(row.getAiResponse())
                            .latestMessageTime(row.getCreateTime()).rounds(1).build();
                }
                cur.setRounds(cur.getRounds() + 1);
                return cur;
            });
        }
        List<ConversationSummaryDTO> summaries = grouped.values().stream()
                .sorted(Comparator.comparing(ConversationSummaryDTO::getLatestMessageTime, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        int from = Math.min(page * size, summaries.size());
        return summaries.subList(from, Math.min(from + size, summaries.size()));
    }

    public ConversationHistoryResponseDTO getConversationHistory(String customerId, String conversationId) {
        requireNotBlank(customerId, "customerId cannot be blank");
        requireNotBlank(conversationId, "conversationId cannot be blank");
        List<AiChatHistory> rows = chatHistoryMapper.selectList(new LambdaQueryWrapper<AiChatHistory>()
                .eq(AiChatHistory::getCustomerId, customerId).apply("BINARY customer_id = BINARY {0}", customerId)
                .eq(AiChatHistory::getConversationId, conversationId).apply("BINARY conversation_id = BINARY {0}", conversationId)
                .eq(AiChatHistory::getIsDeleted, 0).orderByAsc(AiChatHistory::getCreateTime).orderByAsc(AiChatHistory::getId));
        if (rows.isEmpty()) throw new IllegalArgumentException("Conversation not found: " + conversationId);
        List<ConversationHistoryMessageDTO> messages = new ArrayList<>();
        for (AiChatHistory row : rows) {
            messages.add(toMessage(ConversationMessage.Role.USER, row.getUserMessage(), null, null, row));
            messages.add(toMessage(ConversationMessage.Role.ASSISTANT, row.getAiResponse(),
                    row.getFollowUpKey(), row.getFollowUpKey() == null ? null : Integer.valueOf(1).equals(row.getFollowUpConfirmed()), row));
        }
        return ConversationHistoryResponseDTO.builder().customerId(customerId).conversationId(conversationId)
                .rounds(rows.size()).messages(messages).build();
    }

    private static ConversationHistoryMessageDTO toMessage(ConversationMessage.Role role, String content,
            String followUpKey, Boolean followUpConfirmed, AiChatHistory row) {
        return ConversationHistoryMessageDTO.builder().role(role).content(content)
                .followUpTurnKey(followUpKey).followUpConfirmed(followUpConfirmed).timestamp(row.getCreateTime())
                .promptTokens(row.getPromptTokens()).completionTokens(row.getCompletionTokens()).totalTokens(row.getTotalTokens()).build();
    }

    private static void requireNotBlank(String value, String msg) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(msg);
    }
}
