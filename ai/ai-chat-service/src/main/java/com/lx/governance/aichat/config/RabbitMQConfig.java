package com.lx.governance.aichat.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {
    public static final String CHAT_HISTORY_SYNC_QUEUE = "chat.history.sync.queue";
    public static final String CHAT_HISTORY_SYNC_EXCHANGE = "chat.history.sync.exchange";
    public static final String CHAT_HISTORY_SYNC_ROUTING_KEY = "chat.history.sync";

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        template.setMandatory(true);
        return template;
    }

    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory, MessageConverter jsonMessageConverter,
            SimpleRabbitListenerContainerFactoryConfigurer configurer) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connectionFactory);
        factory.setMessageConverter(jsonMessageConverter);
        return factory;
    }

    @Bean
    public Queue chatHistorySyncQueue() {
        return new Queue(CHAT_HISTORY_SYNC_QUEUE, true);
    }

    @Bean
    public DirectExchange chatHistorySyncExchange() {
        return new DirectExchange(CHAT_HISTORY_SYNC_EXCHANGE, true, false);
    }

    @Bean
    public Binding chatHistorySyncBinding() {
        return BindingBuilder.bind(chatHistorySyncQueue()).to(chatHistorySyncExchange()).with(CHAT_HISTORY_SYNC_ROUTING_KEY);
    }
}
