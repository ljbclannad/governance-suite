package com.health.agent.client;

import com.health.agent.model.Message;
import com.lx.governance.agentplatform.model.PlatformCostScope;
import com.lx.governance.agentplatform.runtime.PlatformMetricsService;
import jakarta.annotation.PreDestroy;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

@Slf4j
@Component
public class DeepSeekClient {
    private final ChatModel chatModel;

    @Value("${agent.deepseek.model:deepseek-chat}")
    private String model;
    @Value("${agent.deepseek.temperature:0.7}")
    private double temperature;
    @Value("${agent.deepseek.max-tokens:2000}")
    private int maxTokens;
    @Value("${agent.deepseek.request-timeout:5s}")
    private Duration requestTimeout;
    @Value("${agent.deepseek.max-retries:2}")
    private int maxRetries;
    @Value("${agent.metrics.cost.prompt-price-per-1k-tokens:0}")
    private double promptPricePer1kTokens;
    @Value("${agent.metrics.cost.completion-price-per-1k-tokens:0}")
    private double completionPricePer1kTokens;

    private volatile ExecutorService requestExecutor;
    private PlatformMetricsService platformMetricsService;

    public DeepSeekClient(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    @Autowired(required = false)
    void setRequestExecutor(@Qualifier("deepSeekRequestExecutor") ExecutorService requestExecutor) {
        this.requestExecutor = requestExecutor;
    }

    @Autowired(required = false)
    void setPlatformMetricsService(PlatformMetricsService platformMetricsService) {
        this.platformMetricsService = platformMetricsService;
    }

    public DeepSeekResponse chat(String systemPrompt, List<Message> messages) {
        long start = System.currentTimeMillis();
        log.info("调用 DeepSeek API, 消息数量: {}", messages.size());
        Prompt prompt = buildPrompt(systemPrompt, messages);
        return callWithRetry("DeepSeek API", start, false, () -> buildResponse(executeWithTimeout(prompt), start));
    }

    public DeepSeekResponse chatStream(String systemPrompt, List<Message> messages, Consumer<String> deltaSink) {
        long start = System.currentTimeMillis();
        log.info("调用 DeepSeek Stream API, 消息数量: {}", messages.size());
        Prompt prompt = buildPrompt(systemPrompt, messages);
        return callWithRetry("DeepSeek Stream API", start, true, () -> executeStream(prompt, deltaSink, start));
    }

    private DeepSeekResponse callWithRetry(String label, long start, boolean stream, Supplier<DeepSeekResponse> action) {
        RuntimeException last = null;
        int attempts = Math.max(1, maxRetries + 1);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                return action.get();
            } catch (RuntimeException e) {
                last = e;
                log.warn("{} 第{}次调用失败: {}", label, attempt, e.getMessage());
                if (attempt == attempts || (stream && !(e instanceof StreamExecutionException se && se.retryable))) break;
            }
        }
        log.error("{} 调用失败, 耗时: {}ms", label, System.currentTimeMillis() - start, last);
        throw last != null ? last : new RuntimeException(label + " 调用失败: 未知错误");
    }

    private Prompt buildPrompt(String systemPrompt, List<Message> messages) {
        List<org.springframework.ai.chat.messages.Message> aiMessages = new ArrayList<>();
        aiMessages.add(new SystemMessage(systemPrompt));
        for (Message msg : messages) {
            if ("user".equals(msg.getRole())) aiMessages.add(new UserMessage(msg.getContent()));
            else if ("assistant".equals(msg.getRole())) aiMessages.add(new AssistantMessage(msg.getContent()));
        }
        return new Prompt(aiMessages, OpenAiChatOptions.builder()
                .withModel(model).withTemperature(temperature).withMaxTokens(maxTokens).build());
    }

    private ChatResponse executeWithTimeout(Prompt prompt) {
        Future<ChatResponse> future;
        try {
            future = getRequestExecutor().submit(() -> chatModel.call(prompt));
        } catch (RejectedExecutionException e) {
            throw new RuntimeException("DeepSeek 请求线程池已饱和", e);
        }
        try {
            return future.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new RuntimeException("DeepSeek API 调用超时: " + requestTimeout, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("DeepSeek API 调用被中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) throw re;
            throw new RuntimeException("DeepSeek API 调用失败: " + cause.getMessage(), cause);
        }
    }

    private DeepSeekResponse executeStream(Prompt prompt, Consumer<String> deltaSink, long start) {
        StringBuilder sb = new StringBuilder();
        AtomicBoolean emitted = new AtomicBoolean(false);
        List<ChatResponse> responses;
        try {
            responses = chatModel.stream(prompt).timeout(requestTimeout).doOnNext(resp -> {
                String delta = extractContent(resp);
                if (!delta.isEmpty()) {
                    emitted.set(true);
                    sb.append(delta);
                    if (deltaSink != null) deltaSink.accept(delta);
                }
            }).collectList().block();
        } catch (RuntimeException e) {
            Throwable cause = e.getCause();
            boolean retryable = !emitted.get();
            if (cause instanceof TimeoutException) {
                throw new StreamExecutionException("DeepSeek API 调用超时: " + requestTimeout, cause, retryable);
            }
            if (cause instanceof RuntimeException re) {
                throw new StreamExecutionException(re.getMessage(), re, retryable);
            }
            throw new StreamExecutionException(e.getMessage(), e, retryable);
        }
        DeepSeekResponse result = (responses == null || responses.isEmpty())
                ? new DeepSeekResponse()
                : buildResponse(responses.get(responses.size() - 1), start);
        result.setContent(sb.toString());
        if (responses == null || responses.isEmpty()) {
            result.setDuration(System.currentTimeMillis() - start);
        }
        return result;
    }

    private DeepSeekResponse buildResponse(ChatResponse response, long start) {
        String content = extractContent(response);
        var metadata = response.getMetadata();
        var usage = metadata != null ? metadata.getUsage() : null;
        if (usage == null) log.warn("DeepSeek API 未返回 token 使用信息");
        long duration = System.currentTimeMillis() - start;
        log.info("DeepSeek API 调用完成, 耗时: {}ms, tokens: prompt={}, completion={}, total={}",
                duration, usage != null ? usage.getPromptTokens() : 0,
                usage != null ? usage.getGenerationTokens() : 0, usage != null ? usage.getTotalTokens() : 0);
        DeepSeekResponse out = new DeepSeekResponse();
        out.setContent(content);
        if (usage != null) {
            out.setPromptTokens(usage.getPromptTokens().intValue());
            out.setCompletionTokens(usage.getGenerationTokens().intValue());
            out.setTotalTokens(usage.getTotalTokens().intValue());
        }
        out.setDuration(duration);
        if (platformMetricsService != null) {
            double cost = (out.getPromptTokens() / 1000.0D) * Math.max(0D, promptPricePer1kTokens)
                    + (out.getCompletionTokens() / 1000.0D) * Math.max(0D, completionPricePer1kTokens);
            platformMetricsService.recordTokenCost(PlatformCostScope.AGENT_WORKFLOW, "doctor-assistant-agent",
                    out.getPromptTokens(), out.getCompletionTokens(), out.getTotalTokens(), cost);
        }
        return out;
    }

    private String extractContent(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) return "";
        String content = response.getResult().getOutput().getContent();
        return content != null ? content : "";
    }

    private ExecutorService getRequestExecutor() {
        if (requestExecutor == null) {
            synchronized (this) {
                if (requestExecutor == null) {
                    requestExecutor = new ThreadPoolExecutor(2, 4, 60000, TimeUnit.MILLISECONDS,
                            new ArrayBlockingQueue<>(16), r -> {
                        Thread t = new Thread(r, "deepseek-request");
                        t.setDaemon(true);
                        return t;
                    }, (r, e) -> { throw new RejectedExecutionException("DeepSeek 请求线程池已饱和"); });
                }
            }
        }
        return requestExecutor;
    }

    @PreDestroy
    void shutdownExecutor() {
        if (requestExecutor != null) requestExecutor.shutdownNow();
    }

    private static final class StreamExecutionException extends RuntimeException {
        private final boolean retryable;

        private StreamExecutionException(String message, Throwable cause, boolean retryable) {
            super(message, cause);
            this.retryable = retryable;
        }
    }

    @Data
    public static class DeepSeekResponse {
        private String content;
        private int promptTokens, completionTokens, totalTokens;
        private long duration;
    }
}
