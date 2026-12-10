package com.resolveflow.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.resolveflow.common.constant.RabbitMqConstants;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 声明持久化业务交换机、工单分诊/自进化队列及死信队列（DLQ）拓扑。 */
@Configuration
public class RabbitMqConfig {

    @Bean
    public TopicExchange ticketEventsExchange() {
        return new TopicExchange(RabbitMqConstants.TICKET_EVENTS_EXCHANGE, true, false);
    }

    @Bean
    public DirectExchange deadLetterExchange() {
        return new DirectExchange(RabbitMqConstants.DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue ticketTriageQueue() {
        // 消费拒绝且不重回队列时自动路由到死信交换机，隔离毒丸消息避免无限循环。
        return QueueBuilder.durable(RabbitMqConstants.QUEUE_TICKET_TRIAGE)
                .withArgument("x-dead-letter-exchange", RabbitMqConstants.DEAD_LETTER_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", RabbitMqConstants.DLQ_TICKET_TRIAGE)
                .build();
    }

    @Bean
    public Queue ticketEvolveQueue() {
        return QueueBuilder.durable(RabbitMqConstants.QUEUE_TICKET_EVOLVE)
                .withArgument("x-dead-letter-exchange", RabbitMqConstants.DEAD_LETTER_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", RabbitMqConstants.DLQ_TICKET_EVOLVE)
                .build();
    }

    @Bean
    public Queue ticketTriageDlq() {
        return QueueBuilder.durable(RabbitMqConstants.DLQ_TICKET_TRIAGE).build();
    }

    @Bean
    public Queue ticketEvolveDlq() {
        return QueueBuilder.durable(RabbitMqConstants.DLQ_TICKET_EVOLVE).build();
    }

    @Bean
    public Queue kbPublishQueue() {
        return QueueBuilder.durable(RabbitMqConstants.QUEUE_KB_PUBLISH)
                .withArgument("x-dead-letter-exchange", RabbitMqConstants.DEAD_LETTER_EXCHANGE)
                .withArgument("x-dead-letter-routing-key", RabbitMqConstants.DLQ_KB_PUBLISH)
                .build();
    }

    @Bean
    public Queue kbPublishDlq() {
        return QueueBuilder.durable(RabbitMqConstants.DLQ_KB_PUBLISH).build();
    }

    @Bean
    public Binding ticketTriageBinding(Queue ticketTriageQueue, TopicExchange ticketEventsExchange) {
        return BindingBuilder.bind(ticketTriageQueue)
                .to(ticketEventsExchange)
                .with(RabbitMqConstants.ROUTING_KEY_TICKET_CREATED);
    }

    @Bean
    public Binding ticketEvolveBinding(Queue ticketEvolveQueue, TopicExchange ticketEventsExchange) {
        return BindingBuilder.bind(ticketEvolveQueue)
                .to(ticketEventsExchange)
                .with(RabbitMqConstants.ROUTING_KEY_TICKET_CLOSED);
    }

    @Bean
    public Binding kbPublishBinding(Queue kbPublishQueue, TopicExchange ticketEventsExchange) {
        return BindingBuilder.bind(kbPublishQueue)
                .to(ticketEventsExchange)
                .with(RabbitMqConstants.ROUTING_KEY_KB_PUBLISH);
    }

    @Bean
    public Binding ticketTriageDlqBinding(Queue ticketTriageDlq, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(ticketTriageDlq)
                .to(deadLetterExchange)
                .with(RabbitMqConstants.DLQ_TICKET_TRIAGE);
    }

    @Bean
    public Binding ticketEvolveDlqBinding(Queue ticketEvolveDlq, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(ticketEvolveDlq)
                .to(deadLetterExchange)
                .with(RabbitMqConstants.DLQ_TICKET_EVOLVE);
    }

    @Bean
    public Binding kbPublishDlqBinding(Queue kbPublishDlq, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(kbPublishDlq)
                .to(deadLetterExchange)
                .with(RabbitMqConstants.DLQ_KB_PUBLISH);
    }

    @Bean
    public MessageConverter rabbitMessageConverter(ObjectMapper objectMapper) {
        JacksonConfig.ensureJavaTimeConfigured(objectMapper);
        return new Jackson2JsonMessageConverter(objectMapper);
    }
}
