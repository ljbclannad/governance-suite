package com.lx.governance.aichat.quota;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class UserQuota {
    private String customerId;
    private QuotaType quotaType;
    private Integer quotaLimit;
    private Integer quotaUsed;
    private LocalDateTime resetTime;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    private Boolean enabled;

    @JsonIgnore
    public int getRemaining() {
        return Math.max(0, quotaLimit - quotaUsed);
    }

    @JsonIgnore
    public boolean isExceeded() {
        return quotaUsed >= quotaLimit;
    }

    public boolean needsReset() {
        return quotaType != QuotaType.TOTAL && resetTime != null && LocalDateTime.now().isAfter(resetTime);
    }

    public LocalDateTime calculateNextResetTime() {
        return nextResetTime(quotaType);
    }

    static LocalDateTime nextResetTime(QuotaType type) {
        LocalDateTime now = LocalDateTime.now();
        return switch (type) {
            case DAILY -> now.plusDays(1).withHour(0).withMinute(0).withSecond(0).withNano(0);
            case MONTHLY -> now.plusMonths(1).withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0).withNano(0);
            case TOTAL -> null;
        };
    }
}
