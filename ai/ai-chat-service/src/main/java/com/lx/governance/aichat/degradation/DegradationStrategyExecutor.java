package com.lx.governance.aichat.degradation;

import com.lx.governance.aichat.dto.ChatResponse;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@RequiredArgsConstructor
public class DegradationStrategyExecutor {
    private static final String CACHE_RESPONSE_PREFIX = "degradation:cache:";
    private static final long CACHE_TTL_HOURS = 24;
    private final DegradationManager degradationManager;
    private final RedisTemplate<String, Object> redisTemplate;

    public int getConversationHistoryRounds() {
        return switch (degradationManager.getCurrentLevel()) {
            case HEAVY -> 2;
            case CRITICAL, CIRCUIT_BREAK -> 0;
            default -> 5;
        };
    }

    public int getMemoryRetrievalCount() {
        return switch (degradationManager.getCurrentLevel()) {
            case NORMAL -> 10;
            case LIGHT -> 5;
            default -> 0;
        };
    }

    public boolean shouldUseCachedResponse() {
        var lvl = degradationManager.getCurrentLevel();
        return lvl == DegradationLevel.CRITICAL || lvl == DegradationLevel.CIRCUIT_BREAK;
    }

    public ChatResponse getCachedResponse(String customerId, String message) {
        if (!shouldUseCachedResponse()) return null;
        try {
            if (redisTemplate.opsForValue().get(cacheKey(customerId, message)) instanceof ChatResponse res) {
                log.info("使用缓存响应 - customerId: {}, level: {}", customerId, degradationManager.getCurrentLevel());
                return res;
            }
        } catch (Exception e) { log.error("获取缓存响应失败", e); }
        return null;
    }

    public void cacheResponse(String customerId, String message, ChatResponse response) {
        try { redisTemplate.opsForValue().set(cacheKey(customerId, message), response, CACHE_TTL_HOURS, TimeUnit.HOURS); }
        catch (Exception e) { log.error("缓存响应失败", e); }
    }

    public ChatResponse getCircuitBreakResponse(String conversationId) {
        return ChatResponse.builder().success(true).message("抱歉，当前服务负载较高，请稍后再试。我们正在努力恢复服务。")
                .conversationId(conversationId).timestamp(System.currentTimeMillis()).build();
    }

    public boolean shouldCallAiApi() { return degradationManager.isFeatureEnabled("aiApi"); }

    public String getDegradationNotice() {
        DegradationLevel lvl = degradationManager.getCurrentLevel();
        if (!lvl.isDegraded()) return null;
        return switch (lvl) {
            case LIGHT -> "\n\n[系统提示: 当前服务负载较高，部分功能已临时关闭]";
            case MEDIUM -> "\n\n[系统提示: 当前服务处于中度降级，响应可能不够完整]";
            case HEAVY -> "\n\n[系统提示: 当前服务处于重度降级，仅提供基础功能]";
            case CRITICAL -> "\n\n[系统提示: 当前服务处于极限模式，可能使用缓存响应]";
            default -> null;
        };
    }

    private static String cacheKey(String customerId, String message) {
        return CACHE_RESPONSE_PREFIX + customerId + ":" + (message.length() > 50 ? message.substring(0, 50) : message).hashCode();
    }
}
