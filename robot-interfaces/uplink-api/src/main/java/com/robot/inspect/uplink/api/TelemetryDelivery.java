package com.robot.inspect.uplink.api;

import com.robot.inspect.telemetry.application.TelemetryService;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.boot.autoconfigure.amqp.SimpleRabbitListenerContainerFactoryConfigurer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "robot.telemetry.enabled", havingValue = "true")
public class TelemetryDelivery {
    private final ObjectMapper json;
    private final TelemetryService store;

    TelemetryDelivery(ObjectMapper json, TelemetryService store) {
        this.json = json;
        this.store = store;
    }

    @Bean
    Queue telemetryQueue() {
        return QueueBuilder.durable(Uplink.TELEMETRY).deadLetterExchange("")
                .deadLetterRoutingKey(Uplink.TELEMETRY + ".dead").build();
    }

    @Bean
    Queue telemetryDeadQueue() {
        return QueueBuilder.durable(Uplink.TELEMETRY+".dead").build();
    }

    @Bean
    static SimpleRabbitListenerContainerFactory telemetryBatchFactory(
            SimpleRabbitListenerContainerFactoryConfigurer configurer, ConnectionFactory connection) {
        var factory = new SimpleRabbitListenerContainerFactory();
        configurer.configure(factory, connection);
        factory.setConsumerBatchEnabled(true);
        factory.setBatchSize(32);
        factory.setReceiveTimeout(200L);
        factory.setBatchReceiveTimeout(1000L);
        return factory;
    }

    @RabbitListener(queues = Uplink.TELEMETRY, containerFactory = "telemetryBatchFactory",
            concurrency = "${robot.uplink.telemetry.concurrency:1}")
    public void consume(List<org.springframework.amqp.core.Message> messages) throws java.io.IOException {
        var events = new ArrayList<Uplink>(messages.size());
        for (var message : messages) {
            events.add(json.readValue(message.getBody(), Uplink.class));
        }
        store.accept(events);
    }
}
