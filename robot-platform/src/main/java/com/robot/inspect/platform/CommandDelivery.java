package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandDispatch;
import com.robot.inspect.common.mq.CommandFeedback;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.command.enabled"}, havingValue = "true")
class CommandDelivery {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CommandDelivery.class);
    private final DeviceCommands commands;
    private final CommandOutcomes outcomes;
    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final long ackSeconds;

    CommandDelivery(DeviceCommands commands, CommandOutcomes outcomes, JdbcTemplate jdbc, RabbitTemplate rabbit,
                    ObjectMapper json, @Value("${robot.command.ack-seconds:15}") long ackSeconds) {
        if (ackSeconds < 1) {
            throw new IllegalArgumentException("ACK timeout must be positive");
        }
        this.commands = commands;
        this.outcomes = outcomes;
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.json = json;
        this.ackSeconds = ackSeconds;
    }

    @Bean
    Queue commandFeedbackQueue() {
        return QueueBuilder.durable(CommandFeedback.QUEUE).deadLetterExchange("")
                .deadLetterRoutingKey(CommandFeedback.QUEUE + ".dead").build();
    }

    @Bean
    Queue commandFeedbackDeadQueue() {
        return QueueBuilder.durable(CommandFeedback.QUEUE + ".dead").build();
    }

    @Scheduled(fixedDelayString = "${robot.command.poll-ms:250}")
    void send() {
        commands.claim().ifPresent(command -> {
            try {
                if (!commands.canPublish(command)) {
                    return;
                }
                String protocol = jdbc.queryForObject("SELECT protocol_type FROM robot_device WHERE device_id=?",
                        String.class, command.deviceId());
                var request = new CommandDispatch(command.commandId(), command.version(), command.deviceId(), protocol,
                        command.commandType(), command.expiresAt().toEpochMilli(), json.convertValue(command.payload(),
                        new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {}));
                Object reply = rabbit.convertSendAndReceive(CommandDispatch.SEND, json.writeValueAsBytes(request));
                if (CommandDispatch.PUBACK.equals(reply)) {
                    outcomes.brokerAck(command, ackSeconds);
                }
            } catch (Exception failure) {
                LOG.warn("Command publication unconfirmed commandId={} reason={}",
                        command.commandId(), failure.getClass().getSimpleName());
            }
        });
    }

    @RabbitListener(queues = CommandFeedback.QUEUE)
    public void feedback(byte[] body) throws Exception {
        outcomes.feedback(json.readValue(body, CommandFeedback.class));
    }
}
