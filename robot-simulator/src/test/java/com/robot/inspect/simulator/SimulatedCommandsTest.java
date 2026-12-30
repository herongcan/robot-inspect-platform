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
    void rejectsInvalidPatrolBeforeAcknowledgingOrPersistingIt() throws Exception {
        var device = device();
        var executions = new AtomicInteger();
        var client = new RecordingClient(new AtomicInteger());
        var commands = new SimulatedCommands(config(device), device, (type, payload) -> {
            executions.incrementAndGet();
            return JSON.createObjectNode().put("success", true);
        });
        var invalid = JSON.createObjectNode().put("cid", ID).put("id", DEVICE)
                .put("kind", "PATROL").put("exp", System.currentTimeMillis() + 60_000);
        invalid.putObject("body").putArray("points").addObject().put("pointId", "first").put("x", 1);
        commands.receive(client, JSON.writeValueAsBytes(invalid));
        assertEquals(0, client.acknowledged.get());
        assertEquals(0, executions.get());
        commands.receive(client, frame());
        assertEquals(1, client.acknowledged.get());
        assertEquals(1, executions.get());
    }

    @Test
    void configuredPointFailureIsReportedAfterAcceptingPatrol() throws Exception {
        var settings = JSON.valueToTree(config(device()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) settings.path("devices").get(0))
                .put("failPointId", "second");
        Path file = directory.resolve("config.json");
        JSON.writeValue(file.toFile(), settings);
        var config = SimulatorConfig.load(file);
        var client = new RecordingClient(new AtomicInteger());
        var patrol = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(frame());
        patrol.put("kind", "PATROL");
        var points = patrol.putObject("body").putArray("points");
        points.addObject().put("pointId", "first").put("x", 1).put("y", 2);
        points.addObject().put("pointId", "second").put("x", 4).put("y", 6);

        new SimulatedCommands(config, config.devices().getFirst())
                .receive(client, JSON.writeValueAsBytes(patrol));

        assertEquals(1, client.acknowledged.get());
        var result = JSON.readTree(client.result).path("body");
        assertFalse(result.required("success").booleanValue());
        assertEquals("second", result.required("failedPointId").textValue());
    }

    @Test
    void suppressesOnlyTheFirstApplicationAckAndReplaysThePersistedResult() throws Exception {
        var settings = JSON.valueToTree(config(device()));
        ((com.fasterxml.jackson.databind.node.ObjectNode) settings.path("devices").get(0))
                .put("suppressFirstAck", true);
        Path file = directory.resolve("config.json");
        JSON.writeValue(file.toFile(), settings);
        var config = SimulatorConfig.load(file);
        var deliveries = new AtomicInteger();
        var client = new RecordingClient(deliveries);
        var executions = new AtomicInteger();
        var commands = new SimulatedCommands(config, config.devices().getFirst(), (type, payload) -> {
            executions.incrementAndGet();
            return JSON.createObjectNode().put("success", true);
        });

        byte[] request = frame();
        commands.receive(client, request);
        assertEquals(0, client.acknowledged.get());
        assertEquals(1, deliveries.get());
        commands.receive(client, request);
        assertEquals(1, client.acknowledged.get());
        assertEquals(2, deliveries.get());
        assertEquals(1, executions.get());
    }

    @Test
    void executionInterruptedBeforeSavingResultRemainsUnresolvedOnRestart() throws Exception {
        var device = device();
        var config = config(device);
        var client = new RecordingClient(new AtomicInteger());
        var interrupted = new SimulatedCommands(config, device, (type, payload) -> {
            throw new IllegalStateException("Execution interrupted");
        });
        byte[] request = frame();
        assertThrows(IllegalStateException.class, () -> interrupted.receive(client, request));
        var recovered = new SimulatedCommands(config, device, (type, payload) -> {
            fail("Uncertain execution must not run again");
            return null;
        });
        recovered.resume(client);
        recovered.receive(client, request);
        assertEquals(1, client.acknowledged.get());
        assertEquals(0, client.delivered.get());
    }

    @Test
    void expiredAcceptedCommandDoesNotStartDuringRecovery() throws Exception {
        var device = device();
        var config = config(device);
        var client = new RecordingClient(new AtomicInteger());
        var commands = new SimulatedCommands(config, device, (type, payload) -> {
            fail("An expired pending command must not start");
            return null;
        });
        var accepted = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(frame());
        accepted.put("exp", System.currentTimeMillis() - 1000);
        Path state = directory.resolve("commands")
                .resolve(java.util.HexFormat.of().formatHex(DEVICE.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        JSON.writeValue(state.resolve(ID + ".accepted").toFile(), JSON.createObjectNode().set("frame", accepted));
        commands.resume(client);
        assertEquals(0, client.acknowledged.get());
    }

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
        private final AtomicInteger acknowledged = new AtomicInteger();
        private byte[] result;

        private RecordingClient(AtomicInteger delivered) throws MqttException {
            super("tcp://localhost:1", "test-" + UUID.randomUUID());
            this.delivered = delivered;
        }

        @Override
        public void publish(String topic, byte[] payload, int qos, boolean retained) throws MqttException {
            if (topic.endsWith("/command/result")) {
                result = payload;
                delivered.incrementAndGet();
            } else if (topic.endsWith("/command/ack")) {
                acknowledged.incrementAndGet();
            }
        }
    }
}
