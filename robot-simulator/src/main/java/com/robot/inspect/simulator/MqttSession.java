package com.robot.inspect.simulator;

import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class MqttSession implements AutoCloseable {
    private static final int CONNECT_SECONDS = 5;
    private static final long OPERATION_MILLIS = 15000;
    private static final long DISCONNECT_MILLIS = 1000;
    private static final System.Logger LOG = System.getLogger(MqttSession.class.getName());
    private final SimulatorConfig config;
    private final SimulatorConfig.Device device;
    private final SSLSocketFactory tls;
    private MqttClient client;
    private SequenceStore sequence;
    private SimulatedCommands commands;
    private ScheduledExecutorService timer;
    private boolean telemetryOnly;
    private byte[] latest;
    private byte[] previous;

    synchronized void telemetryOnly(boolean enabled) {
        telemetryOnly = enabled;
    }

    synchronized void replayHeartbeat(boolean older) throws MqttException {
        byte[] frame = older ? previous : latest;
        if (!isRunning() || frame == null) {
            throw new IllegalStateException("No captured heartbeat for active session");
        }
        client.publish("robot/" + device.deviceId() + "/heartbeat", frame, 1, false);
    }

    MqttSession(SimulatorConfig config, SimulatorConfig.Device device, SSLSocketFactory tls) {
        this.config = config;
        this.device = device;
        this.tls = tls;
    }

    synchronized boolean isRunning() {
        return timer != null && client.isConnected();
    }

    synchronized void start() throws IOException, MqttException {
        if (client != null) {
            throw new IllegalStateException("Stop device before restarting");
        }
        try {
            sequence = SequenceStore.open(config.stateDirectory(), device.deviceId());
            commands = new SimulatedCommands(config, device, sequence, fullUplink());
            client = new MqttClient(config.brokerUri(), device.deviceId(), new MemoryPersistence());
            client.setTimeToWait(OPERATION_MILLIS);
            connect();
            subscribeCommands();
            if (fullUplink()) {
                sendState("event", "DEVICE_EVENT", java.util.Map.of("eventType", "BOOT"));
            }
            publish();
            var scheduler = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().name("heartbeat-" + device.deviceId()).factory());
            timer = scheduler;
            scheduler.scheduleWithFixedDelay(() -> tick(scheduler), config.heartbeatSeconds(),
                    config.heartbeatSeconds(), TimeUnit.SECONDS);
        } catch (IOException | MqttException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private void connect() throws MqttException {
        var options = new MqttConnectOptions();
        options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        options.setSocketFactory(tls);
        options.setHttpsHostnameVerificationEnabled(true);
        options.setUserName(device.deviceId());
        options.setCleanSession(true);
        options.setAutomaticReconnect(false);
        options.setConnectionTimeout(CONNECT_SECONDS);
        char[] secret = device.readSecret();
        try {
            options.setPassword(secret);
            client.connect(options);
        } finally {
            Arrays.fill(secret, '\0');
            Arrays.fill(options.getPassword(), '\0');
        }
    }

    private void subscribeCommands() throws IOException, MqttException {
        var transport = client;
        var commandHandler = commands;
        int[] granted = transport.subscribeWithResponse("robot/" + device.deviceId() + "/command", 1,
                (topic, message) -> {
                    if (!message.isRetained()) {
                        commandHandler.receive(transport, message.getPayload());
                    }
                }).getGrantedQos();
        if (granted.length != 1 || granted[0] != 1) {
            throw new IllegalStateException("Command subscription denied");
        }
        commandHandler.resume(transport);
    }

    private synchronized void tick(ScheduledExecutorService source) {
        if (timer != source) {
            return;
        }
        try {
            if (!client.isConnected()) {
                connect();
                subscribeCommands();
            }
            publish();
        } catch (MqttException transientFailure) {
            LOG.log(System.Logger.Level.WARNING, "MQTT temporarily unavailable deviceId={0} code={1} message={2}",
                    device.deviceId(), transientFailure.getReasonCode(), transientFailure.getMessage());
        } catch (IOException | RuntimeException failure) {
            LOG.log(System.Logger.Level.ERROR, "Heartbeat stopped deviceId={0} error={1}",
                    device.deviceId(), failure.getClass().getSimpleName());
            close();
        }
    }

    private void publish() throws IOException, MqttException {
        long reserved = sequence.next();
        if (telemetryOnly) {
            byte[] data = device.protocolType().telemetry(device.deviceId(), reserved, System.currentTimeMillis());
            client.publish("robot/" + device.deviceId() + "/telemetry", data, 1, false);
            return;
        }
        byte[] frame = device.protocolType().encode(device.deviceId(), reserved, System.currentTimeMillis());
        client.publish("robot/" + device.deviceId() + "/heartbeat", frame, 1, false);
        if (fullUplink()) {
            sendState("status", "DEVICE_STATUS", java.util.Map.of("runningStatus", "IDLE"));
            long telemetrySequence = sequence.next();
            client.publish("robot/" + device.deviceId() + "/telemetry",
                    device.protocolType().telemetry(device.deviceId(), telemetrySequence, System.currentTimeMillis()),
                    1, false);
        }
        previous = latest;
        latest = frame;
    }

    private boolean fullUplink() {
        return Boolean.parseBoolean(System.getenv("ROBOT_UPLINK_FULL"));
    }

    synchronized void temperatureSample(boolean fault) throws IOException, MqttException {
        if (client == null || !client.isConnected()) {
            throw new IllegalStateException("Simulator device is disconnected");
        }
        sendState("telemetry", "TELEMETRY", java.util.Map.of(
                "metric", "temperature", "value", fault ? 75 : 20, "unit", "C"));
    }

    private void sendState(String suffix, String type, java.util.Map<String, ?> payload)
            throws IOException, MqttException {
        client.publish("robot/" + device.deviceId() + "/" + suffix,
                device.protocolType().uplink(device.deviceId(), sequence.next(), System.currentTimeMillis(), type,
                        java.util.UUID.randomUUID().toString(),
                        new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(payload)), 1, false);
    }

    @Override
    public synchronized void close() {
        if (timer != null) {
            timer.shutdown();
            timer = null;
        }
        if (client != null) {
            try {
                client.disconnectForcibly(0, DISCONNECT_MILLIS, client.isConnected());
            } catch (MqttException failure) {
                LOG.log(System.Logger.Level.WARNING, "Disconnect failed deviceId={0}", device.deviceId());
            }
            try {
                client.close(true);
            } catch (MqttException failure) {
                LOG.log(System.Logger.Level.WARNING, "Client close failed deviceId={0}", device.deviceId());
            }
            client = null;
        }
        commands = null;
        if (sequence != null) {
            try {
                sequence.close();
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Sequence close failed deviceId={0}", device.deviceId());
            }
            sequence = null;
        }
    }
}
