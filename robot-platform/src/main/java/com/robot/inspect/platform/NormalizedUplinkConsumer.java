package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.uplink.full"}, havingValue = "true")
class NormalizedUplinkConsumer {
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;

    NormalizedUplinkConsumer(ObjectMapper json, JdbcTemplate jdbc) {
        this.json = json;
        this.jdbc = jdbc;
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

    @RabbitListener(queues = Uplink.NORMALIZED)
    public void consume(byte[] body) throws java.io.IOException {
        Uplink uplink = json.readValue(body, Uplink.class);
        try {
            jdbc.update("""
                    INSERT INTO normalized_uplink_receipt(device_id,message_id,message_type) VALUES(?,?,?)
                    """, uplink.deviceId(), uplink.messageId(), uplink.messageType());
        } catch (DuplicateKeyException duplicate) {
            return;
        }
    }
}
