package com.lx.governance.aichat.degradation;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Builder
public class DegradationContext {
    private DegradationLevel level;
    private String reason;
    private LocalDateTime triggerTime;
    private SystemMetrics metrics;
    private boolean manualTrigger;
    private String triggeredBy;

    @Data
    @Builder
    public static class SystemMetrics {
        private Double cpuUsage;
        private Double memoryUsage;
        private Integer concurrentRequests;
        private Double errorRate;
        private Long avgResponseTime;
        private Boolean aiApiAvailable;
        private Boolean memoryServiceAvailable;
        private Boolean redisAvailable;
    }
}
