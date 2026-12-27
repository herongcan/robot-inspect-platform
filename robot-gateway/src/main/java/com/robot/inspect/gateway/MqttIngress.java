package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandDispatch;
import com.robot.inspect.common.mq.CommandFeedback;
import com.robot.inspect.common.mq.Uplink;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name = "robot.ingress.enabled", havingValue = "true")
final class MqttIngress implements ApplicationRunner, MqttCallbackExtended, HealthIndicator {
    private static final Logger LOG = LoggerFactory.getLogger(MqttIngress.class);
    private final DeviceAdapterRegistry registry;
    private final RabbitTemplate rabbit;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final Environment env;
    private MqttClient client;
    private Path directory;
    private volatile boolean subscribed;

    String publishCommand(CommandDispatch command) throws Exception {
        if (command.deviceId() == null || !command.deviceId().matches("rb-[0-9a-f]{32}")
                || command.commandId() == null || !command.commandId().matches("[0-9a-f-]{36}")) {
            return CommandDispatch.REJECTED;
        }
        var frame = json.createObjectNode();
        switch (command.protocolType()) {
            case MqttDeviceAdapter.PROTOCOL -> {
                frame.put("commandId", command.commandId());
                frame.put("deviceId", command.deviceId());
                frame.put("commandType", command.commandType());
                frame.put("expiresAt", command.expiresMillis());
                frame.set("payload", json.valueToTree(command.payload()));
            }
            case SimulatorDeviceAdapter.PROTOCOL -> {
                frame.put("cid", command.commandId());
                frame.put("id", command.deviceId());
                frame.put("kind", command.commandType());
                frame.put("exp", command.expiresMillis());
                frame.set("body", json.valueToTree(command.payload()));
            }
            default -> { return CommandDispatch.REJECTED; }
        }
        byte[] bytes = json.writeValueAsBytes(frame);
        boolean sent = CommandPublication.publish(java.time.Clock.systemUTC(),
                java.time.Instant.ofEpochMilli(command.expiresMillis()),
                () -> "ALLOW".equals(rabbit.convertSendAndReceive(CommandDispatch.AUTHORIZE,
                        command.commandId() + ":" + command.version() + ":" + command.deviceId())),
                () -> client.publish("robot/" + command.deviceId() + "/command", bytes, 1, false));
        return sent ? CommandDispatch.PUBACK : CommandDispatch.REJECTED;
    }

    @Override
    public Health health() {
        return subscribed && client.isConnected() ? Health.up().build() : Health.down().build();
    }

    MqttIngress(DeviceAdapterRegistry registry, RabbitTemplate rabbit, ObjectMapper json,
                MeterRegistry metrics, Environment env) {
        this.registry = registry;
        this.rabbit = rabbit;
        this.json = json;
        this.metrics = metrics;
        this.env = env;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var input = Files.newInputStream(Path.of(env.getRequiredProperty("ROBOT_MQTT_CA")))) {
            trust.setCertificateEntry("broker", CertificateFactory.getInstance("X.509").generateCertificate(input));
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        var options = new MqttConnectOptions();
        options.setSocketFactory(tls.getSocketFactory());
        options.setHttpsHostnameVerificationEnabled(true);
        options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        options.setConnectionTimeout(5);
        options.setCleanSession(false);
        options.setAutomaticReconnect(true);
        options.setUserName(env.getRequiredProperty("ROBOT_MQTT_USER"));
        options.setPassword(env.getRequiredProperty("ROBOT_MQTT_PASSWORD").toCharArray());
        String uri = "ssl://" + env.getProperty("ROBOT_MQTT_HOST", "localhost") + ":" + env.getProperty("MQTTS_PORT", "18883");
        directory = Files.createDirectories(Path.of(env.getRequiredProperty("ROBOT_MQTT_STATE")));
        client = new MqttClient(uri, options.getUserName(), new MemoryPersistence());
        client.setTimeToWait(10000);
        client.setCallback(this);
        metrics.gauge("robot.mqtt.connected", client, connection -> connection.isConnected() ? 1 : 0);
        client.connect(options);
        subscribe();
    }

    private void subscribe() throws MqttException {
        String[] topics = env.getProperty("robot.uplink.full", Boolean.class, false)
                ? java.util.Arrays.stream(DeviceMessage.MessageType.values()).map(type -> "robot/+/" + type.suffix)
                    .toArray(String[]::new)
                : env.getProperty("robot.command.enabled", Boolean.class, false)
                ? new String[]{"robot/+/heartbeat", "robot/+/telemetry", "robot/+/command/ack", "robot/+/command/result"}
                : new String[]{"robot/+/heartbeat", "robot/+/telemetry"};
        int[] qos = new int[topics.length];
        java.util.Arrays.fill(qos, 1);
        int[] granted = client.subscribeWithResponse(topics, qos).getGrantedQos();
        if (!java.util.Arrays.equals(granted, qos)) {
            throw new IllegalStateException("Missing MQTT grants");
        }
        subscribed = true;
    }

    @Override
    public void connectComplete(boolean reconnect, String uri) {
        if (reconnect) {
            try {
                subscribe();
            } catch (MqttException | IllegalStateException failure) {
                LOG.error("MQTT resubscription failed");
                metrics.counter("robot.mqtt.subscription.failures").increment();
            }
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage packet) throws Exception {
        long received = System.currentTimeMillis();
        String[] parts = topic.split("/", -1);
        boolean feedback = parts.length == 4 && "command".equals(parts[2])
                && ("ack".equals(parts[3]) || "result".equals(parts[3]));
        if (packet.isRetained() || (parts.length != 3 && !feedback) || !parts[1].matches("rb-[0-9a-f]{32}")) {
            metrics.counter("robot.ingress.rejected").increment();
            return;
        }
        String id = parts[1];
        var pending = new IngressReceipt(directory, packet.getId());
        try {
            received = pending.receive(topic, packet.getPayload(), received);
            var reply = (byte[]) rabbit.convertSendAndReceive(Uplink.PROFILE, id);
            if (reply == null) {
                throw new IllegalStateException("Device lookup timed out");
            }
            var profile = json.readValue(reply, Uplink.Profile.class);
            boolean full = env.getProperty("robot.uplink.full", Boolean.class, false);
            if (feedback && (!full || isLegacyFeedback(packet.getPayload(), parts[3]))) {
                forwardFeedback(packet.getPayload(), id, profile, parts[3], full, received);
                pending.complete();
                return;
            }
            DeviceMessage frame;
            try {
                var registered = new RegisteredDevice(id, profile.protocolType(), true, profile.credentialVersion() > 0);
                frame = registry.decodeUplink(registered, topic, packet.getPayload());
                if (frame.messageId().length() > 128) {
                    throw new IllegalArgumentException("Invalid message ID");
                }
            } catch (IllegalArgumentException invalid) {
                metrics.counter("robot.ingress.rejected").increment();
                pending.complete();
                LOG.warn("Rejected uplink deviceId={}", id);
                return;
            }
            var event = new Uplink(frame.messageId(), id, frame.messageType().name(), frame.timestamp(),
                    frame.sequence(), frame.traceId(), frame.schemaVersion(), frame.payload(), frame.protocolType(),
                    profile.credentialVersion(), received);
            if (full) {
                confirmed(Uplink.NORMALIZED, event, frame.messageId());
            }
            switch (frame.messageType()) {
                case HEARTBEAT -> confirmed(Uplink.STATUS, event, frame.messageId());
                case TELEMETRY -> {
                    if (frame.payload().containsKey("batteryLevel")) {
                        confirmed(Uplink.STATUS, event, frame.messageId());
                    }
                    if (env.getProperty("robot.telemetry.enabled", Boolean.class, false)) {
                        confirmed(Uplink.TELEMETRY, event, frame.messageId());
                    }
                    if (env.getProperty("robot.alarm.enabled", Boolean.class, false)) {
                        confirmed(Uplink.ALARM, event, frame.messageId());
                    }
                }
                case COMMAND_ACK, COMMAND_RESULT -> {
                    if (env.getProperty("robot.command.enabled", Boolean.class, false)) {
                        boolean ack = frame.messageType() == DeviceMessage.MessageType.COMMAND_ACK;
                        confirmed(CommandFeedback.QUEUE, new CommandFeedback((String) frame.payload().get("commandId"),
                                id, profile.credentialVersion(), ack ? "ACK" : "RESULT", frame.payload()), frame.messageId());
                    }
                }
                default -> { }
            }
            pending.complete();
            metrics.counter("robot.ingress.published").increment();
            if (env.getProperty("robot.websocket.enabled", Boolean.class, false)
                    && (frame.messageType() == DeviceMessage.MessageType.HEARTBEAT
                        || frame.messageType() == DeviceMessage.MessageType.DEVICE_STATUS
                        || frame.messageType() == DeviceMessage.MessageType.TELEMETRY)) {
                try {
                    rabbit.send(Uplink.LIVE, MessageBuilder.withBody(json.writeValueAsBytes(event))
                            .setDeliveryMode(MessageDeliveryMode.NON_PERSISTENT).build());
                } catch (org.springframework.amqp.AmqpException unavailable) {
                    metrics.counter("robot.ingress.live.dropped").increment();
                }
            }
            LOG.debug("Published deviceId={} messageId={} traceId={}", id, frame.messageId(), frame.traceId());
        } catch (Exception failure) {
            metrics.counter("robot.ingress.failures").increment();
            LOG.error("MQTT delivery incomplete deviceId={} error={}", id, failure.getClass().getSimpleName());
            throw failure;
        }
    }

    private boolean isLegacyFeedback(byte[] bytes, String suffix) {
        try {
            var frame = DeviceAdapterRegistry.parseMessage(bytes);
            return frame != null && frame.isObject() && frame.size() == ("ack".equals(suffix) ? 2 : 3);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void forwardFeedback(byte[] body, String id, Uplink.Profile profile, String suffix,
                                 boolean full, long received) throws Exception {
        if (profile.credentialVersion() <= 0 || body.length > 262144) {
            return;
        }
        com.fasterxml.jackson.databind.JsonNode frame;
        try {
            frame = json.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return;
        }
        if (frame == null || !frame.isObject()) {
            return;
        }
        boolean vendorA = MqttDeviceAdapter.PROTOCOL.equals(profile.protocolType());
        String command = frame.path(vendorA ? "commandId" : "cid").asText();
        if (!command.matches("[0-9a-f-]{36}") || !id.equals(frame.path(vendorA ? "deviceId" : "id").asText())) {
            return;
        }
        var result = frame.path(vendorA ? "result" : "body");
        boolean ack = "ack".equals(suffix);
        if (!ack && !result.isObject()) {
            return;
        }
        var event = new CommandFeedback(command, id, profile.credentialVersion(), ack ? "ACK" : "RESULT",
                ack ? java.util.Map.of() : json.convertValue(result,
                        new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {}));
        if (full) {
            String messageId = command + ":" + suffix;
            var payload = new java.util.LinkedHashMap<>(event.result());
            payload.put("commandId", command);
            confirmed(Uplink.NORMALIZED, new Uplink(messageId, id, ack ? "COMMAND_ACK" : "COMMAND_RESULT",
                    received, received, command, "1.0", payload, profile.protocolType(),
                    profile.credentialVersion(), received), messageId);
        }
        if (env.getProperty("robot.command.enabled", Boolean.class, false)) {
            confirmed(CommandFeedback.QUEUE, event, command);
        }
    }

    private void confirmed(String queue, Object event, String messageId) throws Exception {
        var receipt = new CorrelationData();
        rabbit.send(queue, MessageBuilder.withBody(json.writeValueAsBytes(event))
                .setMessageId(messageId).setDeliveryMode(MessageDeliveryMode.PERSISTENT).build(), receipt);
        if (!receipt.getFuture().get(5, TimeUnit.SECONDS).isAck() || receipt.getReturned() != null) {
            throw new IllegalStateException("Unconfirmed command feedback");
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        subscribed = false;
        LOG.warn("MQTT disconnected");
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {}

    @PreDestroy
    void stop() throws MqttException {
        if (client != null) {
            client.disconnectForcibly(0, 1000, client.isConnected());
            client.close(true);
        }
    }
}
