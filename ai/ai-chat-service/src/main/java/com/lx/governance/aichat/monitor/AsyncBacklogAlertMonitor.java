package com.lx.governance.aichat.monitor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.lx.governance.aichat.config.AsyncBacklogAlertProperties;
import com.lx.governance.aichat.metrics.AiAsyncBacklogMetrics;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class AsyncBacklogAlertMonitor {

    private final AsyncBacklogAlertProperties properties;
    private final AiAsyncBacklogMetrics backlogMetrics;
    private final Map<String, AlertState> alertStates = new HashMap<>();

    @Scheduled(fixedDelayString = "${ai-chat.async-backlog-alert.check-interval-ms:30000}")
    public void checkBacklogAlerts() {
        if (!properties.isEnabled()) {
            return;
        }
        for (AlertEvent event : inspectAlerts(System.currentTimeMillis())) {
            if (event.recovered()) {
                log.info(event.message());
            } else {
                log.warn(event.message());
            }
        }
    }

    List<AlertEvent> inspectAlerts(long now) {
        List<AlertEvent> events = new ArrayList<>();
        var thresholds = properties.getQueueThresholds();
        evaluateMetric(events, "memory_extraction_queue", "memory.extraction.queue backlog",
                backlogMetrics.memoryExtractionReadyCount(), thresholds.getMemoryExtractionReadyThreshold(), now);
        evaluateMetric(events, "chat_history_sync_queue", "chat.history.sync.queue backlog",
                backlogMetrics.chatHistorySyncReadyCount(), thresholds.getChatHistorySyncReadyThreshold(), now);
        return events;
    }

    private void evaluateMetric(List<AlertEvent> events, String key, String metricName,
                                double currentValue, double threshold, long now) {
        AlertState state = alertStates.computeIfAbsent(key, ignored -> new AlertState());
        if (currentValue >= threshold) {
            if (!state.alerting || now - state.lastAlertAt >= properties.getRepeatAlertIntervalMs()) {
                state.alerting = true;
                state.lastAlertAt = now;
                events.add(new AlertEvent(false,
                        String.format("异步积压告警 - %s=%s, threshold=%s", metricName, format(currentValue), format(threshold))));
            }
        } else if (state.alerting) {
            state.alerting = false;
            state.lastAlertAt = 0L;
            events.add(new AlertEvent(true,
                    String.format("异步积压恢复 - %s=%s, threshold=%s", metricName, format(currentValue), format(threshold))));
        }
    }

    private String format(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.format("%.1f", value);
    }

    private static final class AlertState {
        private boolean alerting;
        private long lastAlertAt;
    }

    record AlertEvent(boolean recovered, String message) {
    }
}
