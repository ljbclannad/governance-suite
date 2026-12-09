package com.lx.governance.aichat.degradation;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class DegradationScheduler {

    private final DegradationManager degradationManager;
    private final DegradationProperties properties;
    private final SystemMetricsCollector metricsCollector;

    @Scheduled(fixedDelayString = "${ai-chat.degradation.check-interval-seconds:10}000")
    public void checkDegradation() {
        if (!properties.isEnabled() || !properties.isAutoEnabled()) {
            return;
        }
        try {
            DegradationContext.SystemMetrics m = metricsCollector.collect();
            if (degradationManager.isDegraded() || System.currentTimeMillis() % 60000 < 10000) {
                log.info("系统指标 - CPU: {}%, Memory: {}%, Concurrent: {}, ErrorRate: {}%, AvgRT: {}ms",
                        String.format("%.1f", m.getCpuUsage() != null ? m.getCpuUsage() : 0.0),
                        String.format("%.1f", m.getMemoryUsage() != null ? m.getMemoryUsage() : 0.0),
                        m.getConcurrentRequests(),
                        String.format("%.1f", m.getErrorRate() != null ? m.getErrorRate() : 0.0),
                        m.getAvgResponseTime());
            }
            degradationManager.autoDecideDegradationLevel(m);
        } catch (Exception e) {
            log.error("降级检查失败", e);
        }
    }

    @Scheduled(fixedRate = 60000)
    public void resetStatistics() {
        metricsCollector.resetStatistics();
        log.debug("统计数据已重置");
    }
}
