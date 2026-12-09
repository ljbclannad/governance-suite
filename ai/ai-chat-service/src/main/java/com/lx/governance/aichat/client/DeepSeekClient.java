package com.lx.governance.aichat.client;

import com.lx.governance.agentplatform.model.PlatformCostScope;
import com.lx.governance.agentplatform.runtime.PlatformMetricsService;
import com.lx.governance.aichat.config.ContextBudgetProperties;
import com.lx.governance.aichat.context.ContextBudgetManager;
import com.lx.governance.aichat.dto.ChatGenerationResult;
import com.lx.governance.aichat.dto.ChatRequest;
import com.lx.governance.aichat.dto.LayeredMemories;
import com.lx.governance.aichat.dto.MemoryItemDTO;
import com.lx.governance.aichat.dto.SessionContext;
import com.lx.governance.aichat.dto.StreamEvent;
import com.lx.governance.aichat.dto.UserProfileDTO;
import com.lx.governance.aichat.exception.AiServiceException;
import com.lx.governance.aichat.exception.ConversationException;
import com.lx.governance.aichat.monitor.TokenMonitor;
import com.lx.governance.aichat.monitor.TokenUsageMetrics;
import com.lx.governance.aichat.stream.MarkdownStreamNormalizer;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.StreamingChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Slf4j
@Component
@RequiredArgsConstructor
public class DeepSeekClient {
    private final ChatModel chatModel;
    private final StreamingChatModel streamingChatModel;
    private final ContextBudgetManager contextBudgetManager;
    private final TokenMonitor tokenMonitor;
    private final ContextBudgetProperties properties;
    private PlatformMetricsService platformMetricsService;

    @Value("${spring.ai.openai.chat.options.model:deepseek-chat}") private String model;
    @Value("${spring.ai.openai.read-timeout:60s}") private Duration streamReadTimeout = Duration.ofSeconds(60);
    @Value("${ai-chat.metrics.cost.prompt-price-per-1k-tokens:0}") private double promptPricePer1kTokens;
    @Value("${ai-chat.metrics.cost.completion-price-per-1k-tokens:0}") private double completionPricePer1kTokens;

    @Autowired(required = false)
    void setPlatformMetricsService(PlatformMetricsService s) { this.platformMetricsService = s; }

    public ChatGenerationResult chat(ChatRequest r, UserProfileDTO p, SessionContext ctx, List<MemoryItemDTO> memories) {
        return chat(r, () -> contextBudgetManager.buildBudgetedSystemPrompt(p, ctx, memories, r.getCustomerId(), r.getConversationId(), r.getMessage()));
    }

    public ChatGenerationResult chat(ChatRequest r, UserProfileDTO p, SessionContext ctx, LayeredMemories memories) {
        return chat(r, () -> contextBudgetManager.buildBudgetedSystemPrompt(p, ctx, memories, r.getCustomerId(), r.getConversationId(), r.getMessage()));
    }

    public Flux<StreamEvent> chatStream(ChatRequest r, UserProfileDTO p, SessionContext ctx, List<MemoryItemDTO> memories) {
        return chatStream(r, () -> contextBudgetManager.buildBudgetedSystemPrompt(p, ctx, memories, r.getCustomerId(), r.getConversationId(), r.getMessage()));
    }

    public Flux<StreamEvent> chatStream(ChatRequest r, UserProfileDTO p, SessionContext ctx, LayeredMemories memories) {
        return chatStream(r, () -> contextBudgetManager.buildBudgetedSystemPrompt(p, ctx, memories, r.getCustomerId(), r.getConversationId(), r.getMessage()));
    }

    private ChatGenerationResult chat(ChatRequest req, Supplier<String> sysPrompt) {
        long start = System.currentTimeMillis();
        try {
            log.info("Calling DeepSeek API for customer: {}, conversationId: {}", req.getCustomerId(), req.getConversationId());
            ChatResponse res = chatModel.call(buildPrompt(req, sysPrompt.get(), false));
            var usage = res.getMetadata().getUsage();
            if (usage == null) {
                log.error("No usage metadata returned from DeepSeek API");
                throw new RuntimeException("Missing token usage metadata from API response");
            }
            long duration = System.currentTimeMillis() - start;
            log.info("DeepSeek API call completed in {}ms, tokens: prompt={}, completion={}, total={}",
                    duration, usage.getPromptTokens(), usage.getGenerationTokens(), usage.getTotalTokens());
            return completeChat(res.getResult().getOutput().getContent(), usage, duration, req.getConversationId());
        } catch (ConversationException e) { throw e; }
        catch (Exception e) {
            log.error("DeepSeek API call failed after {}ms for customer: {}", System.currentTimeMillis() - start, req.getCustomerId(), e);
            for (Throwable cur = e; cur != null; cur = cur.getCause()) {
                if (cur instanceof SocketTimeoutException || cur instanceof TimeoutException) throw AiServiceException.timeout("DeepSeek API 调用超时");
            }
            throw AiServiceException.apiError("DeepSeek API 调用失败", e);
        }
    }

    private Flux<StreamEvent> chatStream(ChatRequest req, Supplier<String> sysPrompt) {
        long start = System.currentTimeMillis();
        // 延迟构建提示词并在订阅阶段捕获预算超限或上游异常，统一转为 SSE ERROR 事件而非中断 HTTP 流
        return Flux.defer(() -> {
            try {
                log.info("Calling DeepSeek API (streaming) for customer: {}, conversationId: {}", req.getCustomerId(), req.getConversationId());
                return streamReply(req, sysPrompt.get(), start);
            } catch (ConversationException e) {
                return Flux.just(StreamEvent.error("消息内容超过本轮预算，请分段发送", e.getErrorCode().getCode()));
            } catch (Exception e) {
                log.error("DeepSeek API streaming failed after {}ms for customer: {}", System.currentTimeMillis() - start, req.getCustomerId(), e);
                return Flux.just(StreamEvent.error("AI 服务暂时不可用，请稍后再试。", 3001));
            }
        }).onErrorResume(e -> {
            log.error("DeepSeek API streaming error", e);
            return Flux.just(StreamEvent.error("AI 服务暂时不可用，请稍后再试。", 3001));
        });
    }

    public ChatGenerationResult chatWithTimeout(ChatRequest req, long timeoutMs) {
        if (timeoutMs <= 0) throw AiServiceException.timeout("意图分析时限已耗尽");
        long start = System.currentTimeMillis();
        String sys = contextBudgetManager.buildBudgetedSystemPrompt(null, null, List.<MemoryItemDTO>of(), req.getCustomerId(), req.getConversationId(), req.getMessage());
        var responses = Flux.defer(() -> streamingChatModel.stream(buildPrompt(req, sys, true))).collectList().timeout(Duration.ofMillis(timeoutMs)).block();
        StringBuilder answer = new StringBuilder();
        Usage usage = null;
        for (ChatResponse res : responses) {
            if (res.getResult() != null && res.getResult().getOutput().getContent() != null) answer.append(res.getResult().getOutput().getContent());
            if (res.getMetadata() != null && toStreamTokenUsage(res.getMetadata().getUsage()) != null) usage = res.getMetadata().getUsage();
        }
        return completeChat(answer.toString(), usage, System.currentTimeMillis() - start, req.getConversationId());
    }

    private Prompt buildPrompt(ChatRequest req, String systemPrompt, boolean streaming) {
        var options = OpenAiChatOptions.builder().withModel(model).withTemperature(0.7).withMaxTokens(2000);
        if (streaming) options.withStreamUsage(true);
        return new Prompt(List.of(new SystemMessage(systemPrompt), new UserMessage(req.getMessage())), options.build());
    }

    private Flux<StreamEvent> streamReply(ChatRequest req, String sysPrompt, long start) {
        String convId = req.getConversationId();
        // 使用 Markdown 流式规范器暂存跨分片语法标记，避免前端渲染半截加粗、链接或代码块
        var normalizer = new MarkdownStreamNormalizer();
        var finalUsage = new AtomicReference<StreamEvent.TokenUsage>();
        return streamingChatModel.stream(buildPrompt(req, sysPrompt, true)).timeout(streamReadTimeout)
                .<StreamEvent>handle((res, sink) -> {
                    // 捕获末包携带的 Token 用量并过滤全零占位包，用于最终 DONE 帧和配额扣减
                    var u = res.getMetadata() == null ? null : toStreamTokenUsage(res.getMetadata().getUsage());
                    if (u != null) finalUsage.set(u);
                    if (res.getResult() != null) {
                        String content = normalizer.onChunk(res.getResult().getOutput().getContent());
                        if (!content.isEmpty()) sink.next(StreamEvent.content(content));
                    }
                })
                .concatWith(Flux.defer(() -> {
                    // 模型流结束后冲刷缓冲区并自动闭合未完结 Markdown 语法，最后发送 DONE 收尾
                    String content = normalizer.finish();
                    StreamEvent.TokenUsage u = finalUsage.get();
                    if (u == null) log.warn("DeepSeek 流式响应未返回有效 Token 用量 - conversationId: {}", convId);
                    StreamEvent done = StreamEvent.done(convId, u);
                    log.info("DeepSeek API streaming completed in {}ms", System.currentTimeMillis() - start);
                    return content.isEmpty() ? Flux.just(done) : Flux.just(StreamEvent.content(content), done);
                }))
                .startWith(StreamEvent.start(convId));
    }

    private StreamEvent.TokenUsage toStreamTokenUsage(Usage usage) {
        if (usage == null) return null;
        Long p = usage.getPromptTokens(), c = usage.getGenerationTokens();
        if (p == null || c == null || p < 0 || c < 0 || p > Integer.MAX_VALUE || c > Integer.MAX_VALUE) return null;
        long total = p + c;
        return (total == 0 || total > Integer.MAX_VALUE) ? null : new StreamEvent.TokenUsage(p.intValue(), c.intValue(), (int) total);
    }

    private ChatGenerationResult completeChat(String content, Usage usage, long duration, String conversationId) {
        if (usage != null) {
            int p = usage.getPromptTokens().intValue(), c = usage.getGenerationTokens().intValue(), t = usage.getTotalTokens().intValue();
            TokenUsageMetrics m = TokenUsageMetrics.builder().timestamp(LocalDateTime.now())
                    .coreProfileTokens(contextBudgetManager.getLastCoreProfileTokens()).memoriesTokens(contextBudgetManager.getLastMemoriesTokens())
                    .conversationTokens(contextBudgetManager.getLastConversationTokens()).extendedProfileTokens(contextBudgetManager.getLastExtendedProfileTokens())
                    .systemPromptTokens(contextBudgetManager.getLastTotalTokens()).promptTokens(p).completionTokens(c)
                    .totalTokens(t).contextBuildTime(duration).apiResponseTime(duration).build();
            m.setOverBudget(p > properties.getTotalBudget());
            if (properties.getAlert().isEnabled()) {
                m.setShouldAlert(p > properties.getAlert().getPromptTokensThreshold() || t > properties.getAlert().getTotalTokensThreshold());
            }
            tokenMonitor.recordTokenUsage(m);
            if (platformMetricsService != null) {
                double cost = (p / 1000.0D) * Math.max(0D, promptPricePer1kTokens) + (c / 1000.0D) * Math.max(0D, completionPricePer1kTokens);
                platformMetricsService.recordTokenCost(PlatformCostScope.DIRECT_CHAT, "ai-chat-direct", p, c, t, cost);
            }
        }
        ChatGenerationResult res = new ChatGenerationResult();
        res.setAnswer(content);
        res.setConversationId(conversationId != null ? conversationId : "conv-" + UUID.randomUUID());
        res.setMessageId("msg-" + UUID.randomUUID());
        ChatGenerationResult.Metadata meta = new ChatGenerationResult.Metadata();
        if (usage != null) meta.recordTokenUsage(ChatGenerationResult.TokenUsage.fromCounts(usage.getPromptTokens(), usage.getGenerationTokens(), usage.getTotalTokens()));
        res.setMetadata(meta);
        return res;
    }
}
