package com.lx.governance.aichat.quota;

import com.lx.governance.aichat.exception.QuotaException;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
@RequiredArgsConstructor
public class QuotaService {
    private static final String QUOTA_CACHE_PREFIX = "quota:";
    private final RedisTemplate<String, Object> redisTemplate;
    private final QuotaRepository quotaRepository;
    private final QuotaUsageRepository quotaUsageRepository;
    private final TransactionTemplate transactionTemplate;

    @Value("${ai-chat.quota.enabled:true}") private boolean quotaEnabled;
    @Value("${ai-chat.quota.default-type:daily}") private String defaultQuotaType;
    @Value("${ai-chat.quota.default-limit:100000}") private int defaultQuotaLimit;

    public UserQuota getUserQuota(String customerId) {
        synchronized (quotaRepository) {
            if (!quotaEnabled) {
                var now = LocalDateTime.now();
                return UserQuota.builder().customerId(customerId).quotaType(parseDefaultQuotaType())
                        .quotaLimit(defaultQuotaLimit).quotaUsed(0).createTime(now).updateTime(now).enabled(false).build();
            }
            UserQuota quota = quotaRepository.findByCustomerId(customerId);
            if (quota == null) quota = createDefaultQuota(customerId);
            return quota.needsReset() ? resetQuota(quota) : quota;
        }
    }

    public void checkQuota(String customerId, int requiredTokens) {
        if (!quotaEnabled) return;
        UserQuota quota = getUserQuota(customerId);
        if (quota.getEnabled() && quota.getRemaining() < requiredTokens) {
            throw QuotaException.exceeded(customerId, quota.getQuotaUsed(), quota.getQuotaLimit());
        }
    }

    @Transactional
    public void consumeQuota(String customerId, String conversationId, String messageId, int promptTokens, int completionTokens) {
        synchronized (quotaRepository) {
            if (!quotaEnabled) return;
            UserQuota quota = getUserQuota(customerId);
            if (!quota.getEnabled()) return;
            if (promptTokens < 0 || completionTokens < 0) throw new IllegalArgumentException("Token 用量不能为负数");
            if (quotaUsageRepository.containsMessage(customerId, conversationId, messageId)) return;
            int total = Math.addExact(promptTokens, completionTokens);
            var now = LocalDateTime.now();
            quota.setQuotaUsed(Math.addExact(quota.getQuotaUsed(), total));
            quota.setUpdateTime(now);
            quotaUsageRepository.save(QuotaUsageRecord.builder().customerId(customerId).conversationId(conversationId)
                    .messageId(messageId).promptTokens(promptTokens).completionTokens(completionTokens)
                    .totalTokens(total).usageTime(now).quotaType(quota.getQuotaType().getCode()).build());
            quotaRepository.update(quota);
            invalidateCache(customerId);
            log.info("配额已消费 - customerId: {}, tokens: {}, remaining: {}/{}", customerId, total, quota.getRemaining(), quota.getQuotaLimit());
        }
    }

    public UserQuota createDefaultQuota(String customerId) {
        synchronized (quotaRepository) {
            UserQuota existing = quotaRepository.findByCustomerId(customerId);
            if (existing != null) return existing;
            return transactionTemplate.execute(status -> {
                QuotaType qt = parseDefaultQuotaType();
                var now = LocalDateTime.now();
                UserQuota q = UserQuota.builder().customerId(customerId).quotaType(qt).quotaLimit(defaultQuotaLimit)
                        .quotaUsed(0).resetTime(UserQuota.nextResetTime(qt)).createTime(now).updateTime(now).enabled(true).build();
                quotaRepository.save(q);
                log.info("创建默认配额 - customerId: {}, type: {}, limit: {}", customerId, qt, defaultQuotaLimit);
                return q;
            });
        }
    }

    public UserQuota resetQuota(UserQuota quota) {
        synchronized (quotaRepository) {
            UserQuota cur = quotaRepository.findByCustomerId(quota.getCustomerId());
            if (cur == null) return createDefaultQuota(quota.getCustomerId());
            return transactionTemplate.execute(status -> {
                log.info("重置配额 - customerId: {}, oldUsed: {}", quota.getCustomerId(), quota.getQuotaUsed());
                cur.setQuotaUsed(0);
                cur.setResetTime(cur.calculateNextResetTime());
                cur.setUpdateTime(LocalDateTime.now());
                quotaRepository.update(cur);
                invalidateCache(quota.getCustomerId());
                return cur;
            });
        }
    }

    @Transactional
    public void updateQuota(String customerId, QuotaType quotaType, int quotaLimit) {
        synchronized (quotaRepository) {
            UserQuota quota = getUserQuota(customerId);
            quota.setQuotaType(quotaType);
            quota.setQuotaLimit(quotaLimit);
            quota.setResetTime(UserQuota.nextResetTime(quotaType));
            quota.setUpdateTime(LocalDateTime.now());
            quotaRepository.update(quota);
            invalidateCache(customerId);
            log.info("更新配额 - customerId: {}, type: {}, limit: {}", customerId, quotaType, quotaLimit);
        }
    }

    public List<QuotaUsageRecord> getUsageHistory(String customerId, LocalDateTime start, LocalDateTime end) {
        return quotaUsageRepository.findByCustomerIdAndTimeRange(customerId, start, end);
    }

    public QuotaStatistics getStatistics(String customerId, LocalDateTime start, LocalDateTime end) {
        List<QuotaUsageRecord> records = getUsageHistory(customerId, start, end);
        int total = 0, prompt = 0, completion = 0;
        for (QuotaUsageRecord r : records) { total += r.getTotalTokens(); prompt += r.getPromptTokens(); completion += r.getCompletionTokens(); }
        return QuotaStatistics.builder().customerId(customerId).startTime(start).endTime(end)
                .totalTokens(total).totalPromptTokens(prompt).totalCompletionTokens(completion).requestCount(records.size()).build();
    }

    private void invalidateCache(String customerId) {
        try { redisTemplate.delete(QUOTA_CACHE_PREFIX + customerId); }
        catch (RuntimeException ex) { log.warn("清理配额旧缓存失败，账户存储中的结算结果仍然有效", ex); }
    }

    private QuotaType parseDefaultQuotaType() {
        try { return QuotaType.valueOf(defaultQuotaType.trim().toUpperCase()); }
        catch (Exception e) { log.warn("无法解析默认配额类型，回退 DAILY - configuredType: {}", defaultQuotaType); return QuotaType.DAILY; }
    }
}
