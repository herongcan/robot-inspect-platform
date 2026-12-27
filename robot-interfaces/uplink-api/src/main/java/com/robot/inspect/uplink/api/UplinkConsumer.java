package com.robot.inspect.uplink.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.device.DeviceStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "robot.ingress.enabled", havingValue = "true")
public class UplinkConsumer {
    private final DeviceStatus status;
    private final ObjectMapper json;
    private final MeterRegistry metrics;

    UplinkConsumer(DeviceStatus status, ObjectMapper json, MeterRegistry metrics) {
        this.status = status;
        this.json = json;
        this.metrics = metrics;
    }

    @Bean
    Queue profileQueue() {
        return QueueBuilder.durable(Uplink.PROFILE).ttl(3000).build();
    }

    @Bean
    Queue statusQueue() {
        return QueueBuilder.durable(Uplink.STATUS).deadLetterExchange("").deadLetterRoutingKey(Uplink.DEAD).build();
    }

    @Bean
    Queue deadQueue() {
        return QueueBuilder.durable(Uplink.DEAD).build();
    }

    @RabbitListener(queues = Uplink.PROFILE)
    public byte[] lookup(String id) throws JsonProcessingException {
        var profile = status.registration(id)
                .map(value -> new Uplink.Profile(value.protocolType(), value.credentialVersion()))
                .orElse(new Uplink.Profile("", 0));
        return json.writeValueAsBytes(profile);
    }

    @RabbitListener(queues = Uplink.STATUS)
    public void consume(byte[] body) throws IOException {
        Uplink event = json.readValue(body, Uplink.class);
        boolean applied = switch (event.messageType()) {
            case "HEARTBEAT" -> status.acceptHeartbeat(event.deviceId(), event.credentialVersion(),
                    event.messageId(), event.sequence(), event.timestamp(), event.receivedMillis());
            case "TELEMETRY" -> status.acceptTelemetry(event.deviceId(), event.credentialVersion(),
                    event.messageId(), event.sequence(), event.timestamp(), event.receivedMillis(),
                    (Integer) event.payload().get("batteryLevel"));
            default -> throw new IllegalArgumentException("Unexpected uplink type");
        };
        metrics.counter(applied ? "robot.status.accepted" : "robot.status.ignored").increment();
        status.refresh(event.deviceId());
    }
}
