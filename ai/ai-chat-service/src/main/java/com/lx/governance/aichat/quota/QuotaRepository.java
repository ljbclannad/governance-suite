package com.lx.governance.aichat.quota;

import org.springframework.stereotype.Repository;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Repository
public class QuotaRepository {
    private final Map<String, UserQuota> quotaStore = new ConcurrentHashMap<>();

    public UserQuota findByCustomerId(String customerId) {
        UserQuota quota = quotaStore.get(customerId);
        return quota == null ? null : quota.toBuilder().build();
    }

    public void save(UserQuota quota) { quotaStore.put(quota.getCustomerId(), quota.toBuilder().build()); }
    public void update(UserQuota quota) { quotaStore.put(quota.getCustomerId(), quota.toBuilder().build()); }
    public void delete(String customerId) { quotaStore.remove(customerId); }
}
