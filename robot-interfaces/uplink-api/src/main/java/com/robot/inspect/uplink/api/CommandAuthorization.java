package com.robot.inspect.uplink.api;

import com.robot.inspect.command.application.DeviceCommands;
import com.robot.inspect.common.mq.CommandDispatch;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.command.enabled"}, havingValue = "true")
public class CommandAuthorization {
    private final DeviceCommands commands;

    CommandAuthorization(DeviceCommands commands) {
        this.commands = commands;
    }

    @Bean
    Queue commandAuthorizationQueue() {
        return QueueBuilder.durable(CommandDispatch.AUTHORIZE).ttl(3000).build();
    }

    @RabbitListener(queues = CommandDispatch.AUTHORIZE)
    public String authorize(String request) {
        String[] parts = request.split(":", -1);
        if (parts.length != 3) {
            return "DENY";
        }
        int version;
        try {
            version = Integer.parseInt(parts[1]);
        } catch (NumberFormatException invalid) {
            return "DENY";
        }
        return commands.canPublish(parts[0], version, parts[2]) ? "ALLOW" : "DENY";
    }
}
