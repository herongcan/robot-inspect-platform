package com.robot.inspect.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SimulatedCommandsTest {
    private static final String ID = UUID.randomUUID().toString();
    private static final String DEVICE = "rb-" + UUID.randomUUID().toString().replace("-", "");
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;

    @Test
    void duplicateAndRestartedCommandsExecuteOnceAndPersistResult() throws Exception {
        var device = device();
        var config = config(device);
        var executions = new AtomicInteger();
        var delivered = new AtomicInteger();
        var client = new RecordingClient(delivered);
        final boolean[] inspected = {false};
        var commands = new SimulatedCommands(config, device, (type, payload) -> {
            inspected[0] = true;
            executions.incrementAndGet();
            return JSON.createObjectNode().put("success", true);
        });
        commands.receive(client, frame());
        commands.receive(client, frame());
        commands.resume(client);
        assertEquals(1, executions.get());
        assertEquals(2, delivered.get());
        var restartedClient = new RecordingClient(delivered);
        final boolean[] restartedExecution = {false};
        var restarted = new SimulatedCommands(config, device, (type, payload) -> {
            restartedExecution[0] = true;
            return JSON.createObjectNode().put("success", true);
        });
        restarted.receive(restartedClient, frame());
        assertTrue(inspected[0]);
        assertFalse(restartedExecution[0]);
        assertEquals(1, executions.get());
        assertEquals(3, delivered.get());
    }

    private SimulatorConfig.Device device() throws Exception {
        var secret = Files.createFile(directory.resolve("secret"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(secret, "secret");
        return new SimulatorConfig.Device(DEVICE, HeartbeatProtocol.MQTT_VENDOR_B, secret);
    }

    private SimulatorConfig config(SimulatorConfig.Device device) {
        return new SimulatorConfig("ssl://localhost:8883", directory.resolve("ca.pem"), directory, 1, List.of(device));
    }

    private byte[] frame() throws Exception {
        var frame = JSON.createObjectNode();
        frame.put("cid", ID);
        frame.put("id", DEVICE);
        frame.put("kind", "PING");
        frame.put("exp", System.currentTimeMillis() + 60_000);
        frame.putObject("body");
        return JSON.writeValueAsBytes(frame);
    }

    private static final class RecordingClient extends MqttClient {
        private final AtomicInteger delivered;

        private RecordingClient(AtomicInteger delivered) throws MqttException {
            super("tcp://localhost:1", "test-" + UUID.randomUUID());
            this.delivered = delivered;
        }

        @Override
        public void publish(String topic, byte[] payload, int qos, boolean retained) throws MqttException {
            if (topic.endsWith("/command/result")) {
                delivered.incrementAndGet();
            }
        }
    }
}
