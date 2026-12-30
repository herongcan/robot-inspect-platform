package com.robot.inspect.uplink.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandDispatch;
import com.robot.inspect.common.mq.CommandFeedback;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.device.DeviceStatus;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "robot.ingress.enabled", havingValue = "true")
public class UplinkConsumer {
    private static final List<String> QUEUES = List.of(Uplink.PROFILE, Uplink.STATUS, Uplink.DEAD,
            Uplink.NORMALIZED, Uplink.NORMALIZED + ".dead", Uplink.TELEMETRY, Uplink.TELEMETRY + ".dead",
            Uplink.ALARM, Uplink.ALARM + ".dead", Uplink.LIVE, CommandDispatch.SEND, CommandDispatch.AUTHORIZE,
            CommandFeedback.QUEUE, CommandFeedback.QUEUE + ".dead");
    private final DeviceStatus status;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final RabbitAdmin rabbit;

    UplinkConsumer(DeviceStatus status, ObjectMapper json, MeterRegistry metrics, ConnectionFactory connection) {
        this.status = status;
        this.json = json;
        this.metrics = metrics;
        this.rabbit = new RabbitAdmin(connection);
        for (String queue : QUEUES) {
            Gauge.builder("robot.mq.queue.messages", rabbit, admin -> queueMessages(admin, queue))
                    .tag("queue", queue).strongReference(true).register(metrics);
        }
    }

    private static double queueMessages(RabbitAdmin rabbit, String queue) {
        try {
            var properties = rabbit.getQueueProperties(queue);
            if (properties == null) return 0;
            Object count = properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
            return count instanceof Number number ? number.doubleValue() : 0;
        } catch (RuntimeException unavailable) {
            return Double.NaN;
        }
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

    // Read-only profile lookups are stateless and safe to run in parallel.
    @RabbitListener(queues = Uplink.PROFILE, concurrency = "${robot.uplink.profile.concurrency:4}")
    public byte[] lookup(String id) throws JsonProcessingException {
        var profile = status.registration(id)
                .map(value -> new Uplink.Profile(value.protocolType(), value.credentialVersion()))
                .orElse(new Uplink.Profile("", 0));
        return json.writeValueAsBytes(profile);
    }

    // Bounded parallel consumption: MySQL row lock in reserveReceipt, watermark conditions and the
    // Lua monotonic cache write keep per-device state serializable without a single-listener ceiling.
    @RabbitListener(queues = Uplink.STATUS, concurrency = "${robot.uplink.status.concurrency:16}")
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
        // Telemetry does not change the heartbeat watermark that drives online status.
        // Refresh the cache on heartbeat; reads fall back to loadState on revision mismatch.
        if ("HEARTBEAT".equals(event.messageType())) {
            status.refresh(event.deviceId());
        }
    }
}
