package com.robot.inspect.uplink.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.alarm.application.AlarmEngine;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="robot.alarm.enabled",havingValue="true")
public class AlarmDelivery {
    private final AlarmEngine engine;
    private final ObjectMapper json;

    AlarmDelivery(AlarmEngine engine,ObjectMapper json) {
        this.engine=engine;
        this.json=json;
    }

    @Bean
    Queue alarmQueue() {
        return QueueBuilder.durable(Uplink.ALARM).deadLetterExchange("")
                .deadLetterRoutingKey(Uplink.ALARM+".dead").build();
    }

    @Bean
    Queue alarmDeadQueue() {
        return QueueBuilder.durable(Uplink.ALARM+".dead").build();
    }

    // Bounded parallel consumption; AlarmEngine locks per-device rows and enforces active-alarm uniqueness.
    @RabbitListener(queues=Uplink.ALARM, concurrency="${robot.uplink.alarm.concurrency:4}")
    public void consume(byte[] body) throws java.io.IOException {
        engine.accept(json.readValue(body,Uplink.class));
    }
}
