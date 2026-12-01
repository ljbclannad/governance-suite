package com.lx.governance.aichat.config;

import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 聊天服务异步后处理 RabbitMQ 配置，查询使用 HTTP。
 */
@Configuration
public class RabbitMQConfig {

    // 对话历史同步队列
    public static final String CHAT_HISTORY_SYNC_QUEUE = "chat.history.sync.queue";
    public static final String CHAT_HISTORY_SYNC_EXCHANGE = "chat.history.sync.exchange";
    public static final String CHAT_HISTORY_SYNC_ROUTING_KEY = "chat.history.sync";

    /**
     * JSON message converter for RabbitMQ messages.
     */
    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    /**
     * 异步后处理消息发送模板
     */
    @Bean
    public org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate(
            ConnectionFactory connectionFactory,
            MessageConverter jsonMessageConverter) {
        org.springframework.amqp.rabbit.core.RabbitTemplate template = new org.springframework.amqp.rabbit.core.RabbitTemplate(
                connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        template.setMandatory(true);
        return template;
    }

    /**
     * Configure RabbitListener container factory with JSON message converter
     */
    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            MessageConverter jsonMessageConverter,
            SimpleRabbitListenerContainerFactoryConfigurer configurer) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setMessageConverter(jsonMessageConverter);
        return factory;
    }

    /**
     * 对话历史同步队列
     */
    @Bean
    public Queue chatHistorySyncQueue() {
        return new Queue(CHAT_HISTORY_SYNC_QUEUE, true);
    }

    /**
     * 对话历史同步交换机
     */
    @Bean
    public DirectExchange chatHistorySyncExchange() {
        return new DirectExchange(CHAT_HISTORY_SYNC_EXCHANGE, true, false);
    }

    /**
     * 对话历史同步绑定
     */
    @Bean
    public org.springframework.amqp.core.Binding chatHistorySyncBinding() {
        return org.springframework.amqp.core.BindingBuilder
                .bind(chatHistorySyncQueue())
                .to(chatHistorySyncExchange())
                .with(CHAT_HISTORY_SYNC_ROUTING_KEY);
    }
}
