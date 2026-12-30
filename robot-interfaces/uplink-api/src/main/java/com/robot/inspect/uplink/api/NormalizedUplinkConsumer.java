package com.robot.inspect.uplink.api;

import com.robot.inspect.telemetry.application.UplinkReceiptRepository;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.uplink.full"}, havingValue = "true")
public class NormalizedUplinkConsumer {
    private final ObjectMapper json;
    private final UplinkReceiptRepository receipts;

    NormalizedUplinkConsumer(ObjectMapper json, UplinkReceiptRepository receipts) {
        this.json = json;
        this.receipts = receipts;
    }

    @Bean
    Queue normalizedQueue() {
        return QueueBuilder.durable(Uplink.NORMALIZED).deadLetterExchange("")
                .deadLetterRoutingKey(Uplink.NORMALIZED + ".dead").build();
    }

    @Bean
    Queue normalizedDeadQueue() {
        return QueueBuilder.durable(Uplink.NORMALIZED + ".dead").build();
    }

    // Bounded parallel consumption; idempotency is guaranteed by the unique receipt key.
    @RabbitListener(queues = Uplink.NORMALIZED, concurrency = "${robot.uplink.normalized.concurrency:16}")
    public void consume(byte[] body) throws java.io.IOException {
        Uplink uplink = json.readValue(body, Uplink.class);
        receipts.record(uplink.deviceId(), uplink.messageId(), uplink.messageType());
    }
}
