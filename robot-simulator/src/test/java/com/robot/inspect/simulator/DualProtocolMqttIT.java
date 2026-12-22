package com.robot.inspect.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class DualProtocolMqttIT {
    private static final ObjectMapper JSON = new ObjectMapper();

    private SimulatorConfig settings() {
        return SimulatorConfig.load(Path.of(System.getenv("ROBOT_IT_CONFIG")));
    }

    @Test
    void observesIndependentTlsHeartbeatsStopAndRestart() throws Exception {
        var config = settings();
        var first = config.devices().getFirst();
        var second = config.devices().get(1);
        assertEquals(HeartbeatProtocol.MQTT_VENDOR_A, first.protocolType());
        assertEquals(HeartbeatProtocol.MQTT_VENDOR_B, second.protocolType());
        assertEquals(1, config.heartbeatSeconds());
        var firstFrames = new ArrayBlockingQueue<JsonNode>(16);
        var secondFrames = new ArrayBlockingQueue<JsonNode>(16);
        String observerId = System.getenv("ROBOT_IT_OBSERVER");
        Path observerFile = Path.of(System.getenv("ROBOT_IT_OBSERVER_FILE"));
        var observer = new MqttClient(config.brokerUri(), observerId, new MemoryPersistence());
        observer.setTimeToWait(10000);
        try {
            var options = new MqttConnectOptions();
            options.setSocketFactory(config.socketFactory());
            options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
            options.setUserName(observerId);
            char[] credential = new SimulatorConfig.Device(observerId, first.protocolType(), observerFile).readSecret();
            try {
                options.setPassword(credential);
                observer.connect(options);
            } finally {
                Arrays.fill(credential, '\0');
                Arrays.fill(options.getPassword(), '\0');
            }
            subscribe(observer, first.deviceId(), firstFrames);
            subscribe(observer, second.deviceId(), secondFrames);
            try (var runner = new SimulatorRunner(config)) {
                runner.startAll();
                long initial = sequence(firstFrames, first.deviceId(), "deviceId", "sequence");
                long other = sequence(secondFrames, second.deviceId(), "id", "seq");
                runner.stop(first.deviceId());
                assertFalse(runner.isRunning(first.deviceId()));
                assertTrue(runner.isRunning(second.deviceId()));
                firstFrames.clear();
                assertNull(firstFrames.poll(1700, TimeUnit.MILLISECONDS));
                assertTrue(sequence(secondFrames, second.deviceId(), "id", "seq") > other);
                runner.start(first.deviceId());
                assertTrue(sequence(firstFrames, first.deviceId(), "deviceId", "sequence") > initial);
            }
            firstFrames.clear();
            secondFrames.clear();
            assertNull(firstFrames.poll(1500, TimeUnit.MILLISECONDS));
            assertTrue(secondFrames.isEmpty());
        } finally {
            if (observer.isConnected()) {
                observer.disconnectForcibly(0, 1000);
            }
            observer.close();
        }
    }

    private void subscribe(MqttClient observer, String id, BlockingQueue<JsonNode> frames) throws MqttException {
        observer.subscribe("robot/" + id + "/heartbeat", 1, (topic, message) -> {
            if (!message.isRetained() && message.getQos() == 1) {
                frames.add(JSON.readTree(message.getPayload()));
            }
        });
    }

    private long sequence(BlockingQueue<JsonNode> frames, String id, String identity, String sequence) throws Exception {
        JsonNode frame = frames.poll(5, TimeUnit.SECONDS);
        assertNotNull(frame);
        assertEquals(id, frame.required(identity).textValue());
        return frame.required(sequence).longValue();
    }

    @Test
    void secondLoginFailureReleasesFirstSessionAndBothLocks() throws Exception {
        var config = settings();
        var first = config.devices().getFirst();
        var second = config.devices().get(1);
        var invalid = new SimulatorConfig.Device(second.deviceId(), second.protocolType(),
                Path.of(System.getenv("ROBOT_IT_WRONG_FILE")));
        var failing = new SimulatorConfig(config.brokerUri(), config.caFile(), config.stateDirectory(),
                1, List.of(first, invalid));
        try (var runner = new SimulatorRunner(failing)) {
            var failure = assertThrows(MqttException.class, runner::startAll);
            assertTrue(failure.getReasonCode() == MqttException.REASON_CODE_NOT_AUTHORIZED
                    || failure.getReasonCode() == MqttException.REASON_CODE_FAILED_AUTHENTICATION);
            assertFalse(runner.isRunning(first.deviceId()));
            assertFalse(runner.isRunning(second.deviceId()));
            try (var retry = new SimulatorRunner(config)) {
                retry.startAll();
                assertTrue(retry.isRunning(first.deviceId()));
                assertTrue(retry.isRunning(second.deviceId()));
            }
        }
    }

    @Test
    void rejectsWrongHostnameAndWrongTrustRoot() throws Exception {
        var config = settings();
        for (var invalid : List.of(
                new SimulatorConfig(System.getenv("ROBOT_IT_WRONG_HOST_URI"), config.caFile(),
                        config.stateDirectory(), 1, config.devices()),
                new SimulatorConfig(config.brokerUri(), Path.of(System.getenv("ROBOT_IT_WRONG_CA")),
                        config.stateDirectory(), 1, config.devices()))) {
            try (var runner = new SimulatorRunner(invalid)) {
                var failure = assertThrows(MqttException.class, runner::startAll);
                assertInstanceOf(javax.net.ssl.SSLHandshakeException.class, failure.getCause());
                assertFalse(runner.isRunning(config.devices().getFirst().deviceId()));
            }
        }
    }
}
