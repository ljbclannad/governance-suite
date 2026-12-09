package com.lx.governance.aichat.service;

import com.lx.governance.aichat.config.RabbitMQConfig;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatHistorySyncMessage;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.entity.AiChatHistory;
import com.lx.governance.aichat.mapper.AiChatHistoryMapper;
import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class ChatAsyncProcessingService {
    private final AiChatHistoryMapper chatHistoryMapper;
    private final RabbitTemplate rabbitTemplate;
    private final MemoryService memoryService;
    private final Executor memoryExtractExecutor;
    private final VisitorIdentityService visitorIdentityService;

    @Value("${ai-chat.chat-history.sync-enabled:true}")
    private boolean syncEnabled;

    public ChatAsyncProcessingService(AiChatHistoryMapper chatHistoryMapper, RabbitTemplate rabbitTemplate,
            MemoryService memoryService, @Qualifier("memoryExtractExecutor") Executor memoryExtractExecutor,
            VisitorIdentityService visitorIdentityService) {
        this.chatHistoryMapper = chatHistoryMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.memoryService = memoryService;
        this.memoryExtractExecutor = memoryExtractExecutor;
        this.visitorIdentityService = visitorIdentityService;
    }

    public void handleChatCompleted(ChatRequest request, ChatGenerationResult response, String correlationId) {
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    persistHistory(request, response);
                    triggerMemoryExtraction(request, response, correlationId);
                } catch (Exception e) {
                    log.error("异步处理聊天结果失败 - customerId: {}, correlationId: {}", request.getCustomerId(), correlationId, e);
                }
            }, memoryExtractExecutor);
        } catch (RejectedExecutionException ex) {
            log.warn("后处理线程池已满，直接保存历史 - conversationId: {}, correlationId: {}", response.getConversationId(), correlationId);
            persistHistory(request, response);
        }
    }

    private void persistHistory(ChatRequest request, ChatGenerationResult response) {
        AiChatHistory h = new AiChatHistory();
        try {
            h.setCustomerId(request.getCustomerId());
            h.setConversationId(response.getConversationId());
            h.setUserMessage(request.getMessage());
            h.setAiResponse(response.getAnswer());
            if (response.getMetadata() != null) {
                var u = response.getMetadata().resolveTokenUsage();
                h.setPromptTokens(u.promptTokens());
                h.setCompletionTokens(u.completionTokens());
                h.setTotalTokens(u.totalTokens());
            }
            h.setCreateTime(LocalDateTime.now());
            h.setIsDeleted(0);
            chatHistoryMapper.insert(h);
        } catch (Exception e) {
            log.error("保存对话历史失败 - conversationId: {}", request.getConversationId(), e);
            return;
        }
        if (syncEnabled) {
            try {
                var msg = ChatHistorySyncMessage.builder().id(h.getId()).customerId(h.getCustomerId())
                        .conversationId(h.getConversationId()).userMessage(h.getUserMessage()).aiResponse(h.getAiResponse())
                        .promptTokens(h.getPromptTokens()).completionTokens(h.getCompletionTokens())
                        .totalTokens(h.getTotalTokens()).createTime(h.getCreateTime()).build();
                rabbitTemplate.convertAndSend(RabbitMQConfig.CHAT_HISTORY_SYNC_EXCHANGE, RabbitMQConfig.CHAT_HISTORY_SYNC_ROUTING_KEY, msg);
            } catch (Exception e) {
                log.error("发送对话历史同步消息失败 - id: {}", h.getId(), e);
            }
        }
    }

    private void triggerMemoryExtraction(ChatRequest request, ChatGenerationResult response, String correlationId) {
        try {
            if (visitorIdentityService.isVisitor(request.getCustomerId())) {
                log.debug("visitor 模式跳过长期记忆提取 - customerId: {}, correlationId: {}", request.getCustomerId(), correlationId);
                return;
            }
            memoryService.extractMemory(request.getGroupId(), request.getCustomerId(), request.getMessage(), response.getAnswer());
        } catch (Exception e) {
            log.error("记忆提取触发失败 - customerId: {}, correlationId: {}", request.getCustomerId(), correlationId, e);
        }
    }
}
