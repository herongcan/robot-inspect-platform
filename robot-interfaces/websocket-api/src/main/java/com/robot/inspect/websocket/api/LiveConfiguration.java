package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.common.mq.LiveQueues;
import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.device.DeviceStatus;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;

@Configuration(proxyBeanMethods = false)
@EnableWebSocket
@ConditionalOnProperty(name = "robot.websocket.enabled", havingValue = "true")
public class LiveConfiguration {
    @Bean
    LiveWebSocket liveWebSocket(JwtAccessTokens tokens, ObjectMapper json, MeterRegistry metrics,
                                @Value("${robot.websocket.max-sessions:128}") int maxSessions,
                                @Value("${robot.websocket.buffer:32}") int buffer) {
        return new LiveWebSocket(tokens, json, metrics, maxSessions, buffer);
    }

    @Bean
    WebSocketConfigurer liveWebSocketConfigurer(LiveWebSocket sockets) {
        return registry -> registry.addHandler(sockets, "/api/v1/ws")
                .addInterceptors(new LiveHandshakeInterceptor());
    }

    @Bean
    LiveDelivery liveDelivery(ObjectMapper json, DeviceStatus devices, LiveWebSocket sockets) {
        return new LiveDelivery(json, devices, sockets);
    }

    @Bean
    static Queue liveQueue() {
        return liveQueue(Uplink.LIVE).build();
    }

    @Bean
    @ConditionalOnProperty(name = "robot.websocket.partitioned", havingValue = "true")
    static Declarables partitionedLiveQueues(ConnectionFactory connection, MeterRegistry metrics) {
        var admin = new RabbitAdmin(connection);
        io.micrometer.core.instrument.Gauge.builder("robot.mq.queue.messages", admin, value ->
                LiveQueues.PARTITIONS.stream().mapToDouble(name -> {
                    try {
                        var properties = value.getQueueProperties(name);
                        if (properties == null) return Double.NaN;
                        var size = properties.get(RabbitAdmin.QUEUE_MESSAGE_COUNT);
                        return size instanceof Number number ? number.doubleValue() : Double.NaN;
                    } catch (org.springframework.amqp.AmqpException unavailable) {
                        return Double.NaN;
                    }
                }).sum()).tag("queue", Uplink.LIVE + ".aggregate").strongReference(true).register(metrics);
        return new Declarables(LiveQueues.PARTITIONS.stream()
                .map(name -> liveQueue(name).withArgument("x-single-active-consumer", true).build()).toList());
    }

    private static QueueBuilder liveQueue(String name) {
        return QueueBuilder.durable(name).ttl(15000).maxLength(256)
                .maxLengthBytes(8 * 1024 * 1024);
    }
}
