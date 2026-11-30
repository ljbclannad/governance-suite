package com.lx.governance.aichat.metrics;

import java.util.Properties;
import java.util.function.ToDoubleFunction;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.stereotype.Component;

import com.lx.governance.aichat.config.RabbitMQConfig;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

@Component
public class AiAsyncBacklogMetrics {

    private final AmqpAdmin amqpAdmin;

    public AiAsyncBacklogMetrics(
            MeterRegistry meterRegistry,
            AmqpAdmin amqpAdmin) {
        this.amqpAdmin = amqpAdmin;

        bindQueueGauge(meterRegistry, "chat_history_sync", RabbitMQConfig.CHAT_HISTORY_SYNC_QUEUE, "ready");
        bindQueueGauge(meterRegistry, "chat_history_sync", RabbitMQConfig.CHAT_HISTORY_SYNC_QUEUE, "consumers");
        bindQueueGauge(meterRegistry, "memory_extraction", "memory.extraction.queue", "ready");
        bindQueueGauge(meterRegistry, "memory_extraction", "memory.extraction.queue", "consumers");
    }

    private void bindQueueGauge(
            MeterRegistry meterRegistry,
            String queueAlias,
            String queueName,
            String metricType) {
        ToDoubleFunction<AiAsyncBacklogMetrics> valueFunction = "consumers".equals(metricType)
                ? metrics -> metrics.readQueueConsumerCount(queueName)
                : metrics -> metrics.readQueueReadyCount(queueName);
        Gauge.builder("ai.async.queue.backlog", this, valueFunction)
                .description("Async queue backlog and consumer gauges")
                .tag("queue", queueAlias)
                .tag("metric_type", metricType)
                .register(meterRegistry);
    }

    double readQueueReadyCount(String queueName) {
        return readQueueMetric(queueName, RabbitAdmin.QUEUE_MESSAGE_COUNT);
    }

    double readQueueConsumerCount(String queueName) {
        return readQueueMetric(queueName, RabbitAdmin.QUEUE_CONSUMER_COUNT);
    }

    public double chatHistorySyncReadyCount() {
        return readQueueReadyCount(RabbitMQConfig.CHAT_HISTORY_SYNC_QUEUE);
    }

    public double memoryExtractionReadyCount() {
        return readQueueReadyCount("memory.extraction.queue");
    }

    private double readQueueMetric(String queueName, Object propertyKey) {
        try {
            Properties properties = amqpAdmin.getQueueProperties(queueName);
            if (properties == null) {
                return 0D;
            }
            Object value = properties.get(propertyKey);
            return value instanceof Number ? ((Number) value).doubleValue() : 0D;
        } catch (Exception ignored) {
            return 0D;
        }
    }
}
