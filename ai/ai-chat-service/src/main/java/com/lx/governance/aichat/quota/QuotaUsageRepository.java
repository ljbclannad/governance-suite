package com.lx.governance.aichat.quota;

import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

@Repository
public class QuotaUsageRepository {

    private final ConcurrentHashMap<Long, QuotaUsageRecord> recordStore = new ConcurrentHashMap<>();
    private final AtomicLong idGenerator = new AtomicLong(1);

    public boolean containsMessage(String customerId, String conversationId, String messageId) {
        return messageId != null && !messageId.isBlank() && recordStore.values().stream().anyMatch(r ->
                Objects.equals(customerId, r.getCustomerId())
                        && Objects.equals(conversationId, r.getConversationId())
                        && Objects.equals(messageId, r.getMessageId()));
    }

    public void save(QuotaUsageRecord record) {
        record.setId(idGenerator.getAndIncrement());
        recordStore.put(record.getId(), record);
    }

    public List<QuotaUsageRecord> findByCustomerIdAndTimeRange(String customerId, LocalDateTime start, LocalDateTime end) {
        return recordStore.values().stream()
                .filter(r -> r.getCustomerId().equals(customerId))
                .filter(r -> !r.getUsageTime().isBefore(start) && !r.getUsageTime().isAfter(end))
                .toList();
    }

    public List<QuotaUsageRecord> findByCustomerId(String customerId) {
        return recordStore.values().stream().filter(r -> r.getCustomerId().equals(customerId)).toList();
    }
}
