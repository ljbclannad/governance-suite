package com.lx.governance.aichat.degradation;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "ai-chat.degradation")
public class DegradationProperties {
    private boolean enabled;
    private boolean autoEnabled = true;
    private Thresholds thresholds = new Thresholds();
    private RecoveryThresholds recovery = new RecoveryThresholds();
    private int checkIntervalSeconds = 10;

    @Data
    public static class Thresholds {
        private LevelThreshold light = new LevelThreshold(70.0, 70.0, 100, 5.0, 3000L);
        private LevelThreshold medium = new LevelThreshold(80.0, 80.0, 200, 10.0, 5000L);
        private LevelThreshold heavy = new LevelThreshold(85.0, 85.0, 300, 20.0, 8000L);
        private LevelThreshold critical = new LevelThreshold(90.0, 90.0, 500, 30.0, 10000L);
        private LevelThreshold circuitBreak = new LevelThreshold(95.0, 95.0, 1000, 50.0, 15000L);
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class LevelThreshold {
        private Double cpuUsage;
        private Double memoryUsage;
        private Integer concurrentRequests;
        private Double errorRate;
        private Long avgResponseTime;
    }

    @Data
    public static class RecoveryThresholds {
        private double factor = 0.8;
        private int durationSeconds = 30;
    }
}
