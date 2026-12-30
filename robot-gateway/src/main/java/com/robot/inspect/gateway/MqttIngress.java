package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandDispatch;
import com.robot.inspect.common.mq.CommandFeedback;
import com.robot.inspect.common.mq.Uplink;
import com.robot.inspect.common.mq.LiveQueues;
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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
    private final IngressDispatcher dispatcher;
    private final String[] topics;
    private final ScheduledExecutorService subscriptions = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("mqtt-subscribe-", 0).factory());
    private MqttClient client;
    private MqttConnectOptions connectOptions;
    private Path directory;
    private volatile boolean subscribed;
    private volatile boolean stopping;
    private volatile long sessionGeneration;
    private volatile boolean resetting;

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
        this.topics = subscriptionTopics(env);
        int shards = env.getProperty("robot.ingress.shards", Integer.class, 24);
        int queueCapacity = env.getProperty("robot.ingress.queue.capacity", Integer.class, 256);
        int batchSize = env.getProperty("robot.ingress.batch.size", Integer.class, 24);
        this.dispatcher = new IngressDispatcher(shards, queueCapacity, batchSize, metrics);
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
        connectOptions = options;
        String uri = "ssl://" + env.getProperty("ROBOT_MQTT_HOST", "localhost") + ":" + env.getProperty("MQTTS_PORT", "18883");
        directory = Files.createDirectories(Path.of(env.getRequiredProperty("ROBOT_MQTT_STATE")));
        client = new MqttClient(uri, options.getUserName(), new MemoryPersistence());
        client.setTimeToWait(10000);
        client.setManualAcks(true);
        client.setCallback(this);
        metrics.gauge("robot.mqtt.connected", client, connection -> connection.isConnected() ? 1 : 0);
        client.connect(options);
        subscribe();
    }

    static String[] subscriptionTopics(Environment env) {
        boolean commands = env.getProperty("robot.command.enabled", Boolean.class, false);
        String owned = env.getProperty("ROBOT_MQTT_DEVICE_IDS");
        if (owned != null && commands) {
            throw new IllegalArgumentException("Explicit MQTT device routing requires uplink-only gateway mode");
        }
        String[] devices = owned == null ? new String[]{"+"} : owned.split(",", -1);
        if (owned != null) {
            var seen = new java.util.HashSet<String>();
            for (String device : devices) {
                if (!device.matches("rb-[0-9a-f]{32}") || !seen.add(device)) {
                    throw new IllegalArgumentException("Invalid MQTT device ownership list");
                }
            }
        }
        String[] suffixes = env.getProperty("robot.uplink.full", Boolean.class, false)
                ? java.util.Arrays.stream(DeviceMessage.MessageType.values()).map(type -> type.suffix)
                    .toArray(String[]::new)
                : commands ? new String[]{"heartbeat", "telemetry", "command/ack", "command/result"}
                : new String[]{"heartbeat", "telemetry"};
        return java.util.Arrays.stream(devices)
                .flatMap(device -> java.util.Arrays.stream(suffixes).map(suffix -> "robot/" + device + "/" + suffix))
                .toArray(String[]::new);
    }

    private void subscribe() throws MqttException {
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
            subscribed = false;
            scheduleSubscribe(0);
        }
    }

    private void scheduleSubscribe(long delayMillis) {
        if (stopping) return;
        subscriptions.schedule(this::attemptSubscribe, delayMillis, TimeUnit.MILLISECONDS);
    }

    private void attemptSubscribe() {
        if (stopping || subscribed || client == null || !client.isConnected()) return;
        try {
            subscribe();
        } catch (MqttException | IllegalStateException failure) {
            LOG.error("MQTT resubscription failed error={}", failure.getClass().getSimpleName());
            metrics.counter("robot.mqtt.subscription.failures").increment();
            if (!stopping && client.isConnected()) {
                scheduleSubscribe(1000);
            }
        }
    }

    @Override
    public void messageArrived(String topic, MqttMessage packet) throws Exception {
        if (resetting || stopping) return;
        long generation = sessionGeneration;
        metrics.counter("robot.ingress.received").increment();
        long received = System.currentTimeMillis();
        String[] parts = topic.split("/", -1);
        boolean feedback = parts.length == 4 && "command".equals(parts[2])
                && ("ack".equals(parts[3]) || "result".equals(parts[3]));
        if (packet.isRetained() || (parts.length != 3 && !feedback) || !parts[1].matches("rb-[0-9a-f]{32}")) {
            metrics.counter("robot.ingress.rejected").increment();
            acknowledge("invalid", packet.getId(), packet.getQos(), null, System.nanoTime(), generation);
            return;
        }
        String id = parts[1];
        String suffix = feedback ? parts[3] : null;
        int packetId = packet.getId();
        int qos = packet.getQos();
        long arrived = System.nanoTime();
        // Manual ACK keeps the callback thread pipelining while PUBACK stays behind
        // RabbitMQ publication confirms. A failed delivery is left unacknowledged for MQTT redelivery.
        dispatcher.submit(id, () -> {
            if (generation == sessionGeneration && !resetting) {
                deliver(topic, packet, received, id, feedback, suffix);
            }
        }).whenComplete((ignored, failure) -> acknowledge(id, packetId, qos, failure, arrived, generation));
    }

    private synchronized void acknowledge(String id, int packetId, int qos, Throwable failure, long arrived,
                                          long generation) {
        if (stopping || resetting || generation != sessionGeneration) return;
        if (failure != null) {
            metrics.counter("robot.ingress.failures").increment();
            LOG.error("MQTT ingress delivery failed deviceId={} error={}", id, failure.getClass().getSimpleName());
            if (qos != 0) requestRedelivery();
            return;
        }
        if (qos == 0) {
            return;
        }
        try {
            client.messageArrivedComplete(packetId, qos);
            metrics.timer("robot.ingress.ack.latency").record(System.nanoTime() - arrived, TimeUnit.NANOSECONDS);
        } catch (MqttException unavailable) {
            metrics.counter("robot.ingress.failures").increment();
            LOG.error("MQTT QoS acknowledgement failed deviceId={} error={}", id, unavailable.getClass().getSimpleName());
            requestRedelivery();
        }
    }

    private void requestRedelivery() {
        resetting = true;
        subscribed = false;
        sessionGeneration++;
        subscriptions.schedule(() -> resumePersistentSession(true), 1, TimeUnit.SECONDS);
    }

    private void resumePersistentSession(boolean disconnect) {
        if (stopping) return;
        try {
            if (disconnect && client.isConnected()) client.disconnectForcibly(0, 1000, false);
            resetting = false;
            if (!client.isConnected()) client.connect(connectOptions);
            attemptSubscribe();
        } catch (MqttException unavailable) {
            resetting = false;
            LOG.warn("MQTT session recovery deferred error={}", unavailable.getClass().getSimpleName());
            if (!stopping) {
                subscriptions.schedule(() -> resumePersistentSession(false), 1, TimeUnit.SECONDS);
            }
        }
    }

    private void deliver(String topic, MqttMessage packet, long received, String id,
                         boolean feedback, String suffix) {
        var pending = new IngressReceipt(directory, packet.getId());
        long started = System.nanoTime();
        long receiptNanos = 0;
        long lookupNanos = 0;
        long confirmNanos = 0;
        try {
            received = pending.receive(topic, packet.getPayload(), received);
            receiptNanos = System.nanoTime() - started;
            long lookupStarted = System.nanoTime();
            var reply = (byte[]) rabbit.convertSendAndReceive(Uplink.PROFILE, id);
            lookupNanos = System.nanoTime() - lookupStarted;
            if (reply == null) {
                throw new IllegalStateException("Device lookup timed out");
            }
            var profile = json.readValue(reply, Uplink.Profile.class);
            boolean full = env.getProperty("robot.uplink.full", Boolean.class, false);
            if (feedback && (!full || isLegacyFeedback(packet.getPayload(), suffix))) {
                forwardFeedback(packet.getPayload(), id, profile, suffix, full, received);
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
            boolean telemetry = frame.messageType() == DeviceMessage.MessageType.TELEMETRY;
            if (full && !telemetry) {
                confirmed(Uplink.NORMALIZED, event, frame.messageId());
            }
            switch (frame.messageType()) {
                case HEARTBEAT -> confirmed(Uplink.STATUS, event, frame.messageId());
                case TELEMETRY -> {
                    var receipts = new java.util.ArrayList<CorrelationData>(4);
                    if (full) {
                        receipts.add(sendForConfirmation(Uplink.NORMALIZED, event, frame.messageId()));
                    }
                    if (frame.payload().containsKey("batteryLevel")) {
                        receipts.add(sendForConfirmation(Uplink.STATUS, event, frame.messageId()));
                    }
                    if (env.getProperty("robot.telemetry.enabled", Boolean.class, false)) {
                        receipts.add(sendForConfirmation(Uplink.TELEMETRY, event, frame.messageId()));
                    }
                    if (env.getProperty("robot.alarm.enabled", Boolean.class, false)) {
                        receipts.add(sendForConfirmation(Uplink.ALARM, event, frame.messageId()));
                    }
                    // These consumers are independent. Retain the MQTT receipt until all confirms arrive.
                    long confirmStarted = System.nanoTime();
                    for (var receipt : receipts) {
                        awaitConfirmation(receipt);
                    }
                    confirmNanos = System.nanoTime() - confirmStarted;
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
            long totalNanos = System.nanoTime() - started;
            metrics.timer("robot.ingress.delivery").record(totalNanos, TimeUnit.NANOSECONDS);
            metrics.timer("robot.ingress.receipt").record(receiptNanos, TimeUnit.NANOSECONDS);
            metrics.timer("robot.ingress.profile").record(lookupNanos, TimeUnit.NANOSECONDS);
            metrics.timer("robot.ingress.confirm").record(confirmNanos, TimeUnit.NANOSECONDS);
            pending.complete();
            metrics.counter("robot.ingress.published").increment();
            if (env.getProperty("robot.websocket.enabled", Boolean.class, false)
                    && (frame.messageType() == DeviceMessage.MessageType.HEARTBEAT
                        || frame.messageType() == DeviceMessage.MessageType.DEVICE_STATUS
                        || frame.messageType() == DeviceMessage.MessageType.TELEMETRY)) {
                try {
                    String liveQueue = LiveQueues.destination(env.getProperty("robot.websocket.partitioned",
                            Boolean.class, false), id);
                    rabbit.send(liveQueue, MessageBuilder.withBody(json.writeValueAsBytes(event))
                            .setDeliveryMode(MessageDeliveryMode.NON_PERSISTENT).build());
                    metrics.counter("robot.ingress.live.published").increment();
                } catch (org.springframework.amqp.AmqpException unavailable) {
                    metrics.counter("robot.ingress.live.dropped").increment();
                }
            }
            LOG.debug("Published deviceId={} messageId={} traceId={}", id, frame.messageId(), frame.traceId());
        } catch (Exception failure) {
            metrics.counter("robot.ingress.failures").increment();
            LOG.error("MQTT delivery incomplete deviceId={} error={}", id, failure.getClass().getSimpleName());
            // Propagate to the QoS 1 callback so the receipt stays and EMQX redelivers.
            throw failure instanceof RuntimeException runtime
                    ? runtime : new IllegalStateException("MQTT delivery incomplete", failure);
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
        awaitConfirmation(sendForConfirmation(queue, event, messageId));
    }

    private CorrelationData sendForConfirmation(String queue, Object event, String messageId)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        var receipt = new CorrelationData();
        rabbit.send(queue, MessageBuilder.withBody(json.writeValueAsBytes(event))
                .setMessageId(messageId).setDeliveryMode(MessageDeliveryMode.PERSISTENT).build(), receipt);
        return receipt;
    }

    private void awaitConfirmation(CorrelationData receipt) throws Exception {
        if (!receipt.getFuture().get(5, TimeUnit.SECONDS).isAck() || receipt.getReturned() != null) {
            throw new IllegalStateException("Unconfirmed RabbitMQ publication");
        }
    }

    @Override
    public synchronized void connectionLost(Throwable cause) {
        sessionGeneration++;
        subscribed = false;
        LOG.warn("MQTT disconnected");
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {}

    @PreDestroy
    void stop() throws MqttException {
        stopping = true;
        subscriptions.shutdownNow();
        dispatcher.close();
        if (client != null) {
            client.disconnectForcibly(0, 1000, client.isConnected());
            client.close(true);
        }
    }
}
