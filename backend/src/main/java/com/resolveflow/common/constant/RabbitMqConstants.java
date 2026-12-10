package com.resolveflow.common.constant;

/** RabbitMQ 持久交换机、业务队列、死信队列及消费者组常量。 */
public final class RabbitMqConstants {

    public static final String TICKET_EVENTS_EXCHANGE = "resolveflow.ticket.events";
    public static final String DEAD_LETTER_EXCHANGE = "resolveflow.dlx";

    public static final String ROUTING_KEY_TICKET_CREATED = "ticket.created";
    public static final String ROUTING_KEY_TICKET_CLOSED = "ticket.closed";
    public static final String ROUTING_KEY_KB_PUBLISH = "kb.publish";

    public static final String QUEUE_TICKET_TRIAGE = "resolveflow.ticket.triage.q";
    public static final String QUEUE_TICKET_EVOLVE = "resolveflow.ticket.evolve.q";
    public static final String QUEUE_KB_PUBLISH = "resolveflow.kb.publish.q";

    public static final String DLQ_TICKET_TRIAGE = "resolveflow.ticket.triage.dlq";
    public static final String DLQ_TICKET_EVOLVE = "resolveflow.ticket.evolve.dlq";
    public static final String DLQ_KB_PUBLISH = "resolveflow.kb.publish.dlq";

    public static final String CONSUMER_GROUP_TRIAGE = "ticket-triage-consumer";
    public static final String CONSUMER_GROUP_EVOLVE = "ticket-evolve-consumer";
    public static final String CONSUMER_GROUP_KB_PUBLISH = "kb-publish-consumer";

    private RabbitMqConstants() {
    }
}
