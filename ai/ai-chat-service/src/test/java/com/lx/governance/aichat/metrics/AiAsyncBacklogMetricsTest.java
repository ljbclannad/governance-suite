package com.lx.governance.aichat.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.rabbit.core.RabbitAdmin;

import com.lx.governance.aichat.config.RabbitMQConfig;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class AiAsyncBacklogMetricsTest {

    @Test
    void shouldExposeOnlyBackgroundQueueGauges() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AmqpAdmin amqpAdmin = mock(AmqpAdmin.class);
        Properties chatHistoryProperties = new Properties();
        chatHistoryProperties.put(RabbitAdmin.QUEUE_MESSAGE_COUNT, 7);
        chatHistoryProperties.put(RabbitAdmin.QUEUE_CONSUMER_COUNT, 2);
        when(amqpAdmin.getQueueProperties(RabbitMQConfig.CHAT_HISTORY_SYNC_QUEUE)).thenReturn(chatHistoryProperties);

        Properties memoryExtractionProperties = new Properties();
        memoryExtractionProperties.put(RabbitAdmin.QUEUE_MESSAGE_COUNT, 5);
        memoryExtractionProperties.put(RabbitAdmin.QUEUE_CONSUMER_COUNT, 1);
        when(amqpAdmin.getQueueProperties("memory.extraction.queue")).thenReturn(memoryExtractionProperties);

        new AiAsyncBacklogMetrics(registry, amqpAdmin);

        assertEquals(7.0, registry.get("ai.async.queue.backlog")
                .tag("queue", "chat_history_sync")
                .tag("metric_type", "ready")
                .gauge()
                .value());
        assertEquals(1.0, registry.get("ai.async.queue.backlog")
                .tag("queue", "memory_extraction")
                .tag("metric_type", "consumers")
                .gauge()
                .value());
        assertNull(registry.find("ai.rpc.pending.requests").gauge());
    }
}
