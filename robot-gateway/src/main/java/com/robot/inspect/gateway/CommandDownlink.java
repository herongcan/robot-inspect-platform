package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandDispatch;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.command.enabled"}, havingValue = "true")
class CommandDownlink {
    private final MqttIngress mqtt;
    private final ObjectMapper json;

    CommandDownlink(MqttIngress mqtt, ObjectMapper json) {
        this.mqtt = mqtt;
        this.json = json;
    }

    @Bean
    Queue commandDownlinkQueue() {
        return QueueBuilder.durable(CommandDispatch.SEND).ttl(3000).build();
    }

    @RabbitListener(queues = CommandDispatch.SEND)
    public String send(byte[] body) throws Exception {
        return mqtt.publishCommand(json.readValue(body, CommandDispatch.class));
    }
}
