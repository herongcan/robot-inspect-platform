package com.robot.inspect.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.MqttClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class SimulatedCommands {
    @FunctionalInterface
    interface Executor {
        JsonNode execute(String type, JsonNode payload);
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private final String device;
    private final boolean vendorA;
    private final Path directory;
    private final Executor executor;
    private final HeartbeatProtocol protocol;
    private final SequenceStore fullSequence;

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, SequenceStore sequence, boolean full)
            throws IOException {
        this(config, device, SimulatedCommands::simulate, full ? sequence : null);
    }

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device) throws java.io.IOException {
        this(config, device, SimulatedCommands::simulate);
    }

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, Executor executor) throws java.io.IOException {
        this(config, device, executor, null);
    }

    private SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, Executor executor,
                              SequenceStore fullSequence) throws IOException {
        this.device = device.deviceId();
        this.protocol = device.protocolType();
        this.fullSequence = fullSequence;
        vendorA = device.protocolType() == HeartbeatProtocol.MQTT_VENDOR_A;
        this.executor = executor;
        directory = Files.createDirectories(config.stateDirectory().resolve("commands")
                .resolve(java.util.HexFormat.of().formatHex(this.device.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }

    synchronized void receive(MqttClient client, byte[] body) throws Exception {
        if (body.length > 262144) {
            return;
        }
        JsonNode frame;
        try {
            frame = JSON.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return;
        }
        if (frame == null || !frame.isObject()) {
            return;
        }
        String id = frame.path(vendorA ? "commandId" : "cid").asText();
        String deviceKey = vendorA ? "deviceId" : "id";
        if (!id.matches("[0-9a-f-]{36}") || !device.equals(frame.path(deviceKey).asText())) {
            return;
        }
        Path record = directory.resolve(id + ".json");
        Path delivered = directory.resolve(id + ".delivered");
        Path accepted = directory.resolve(id + ".accepted");
        if (!Files.isRegularFile(accepted) && !Files.isRegularFile(record)
                && frame.path(vendorA ? "expiresAt" : "exp").asLong() <= System.currentTimeMillis()) {
            return;
        }
        if (!Files.isRegularFile(accepted)) {
            write(id, accepted, JSON.writeValueAsBytes(frame));
        }
        finish(client, id, accepted, record, delivered);
    }

    private void finish(MqttClient client, String id, Path accepted, Path record, Path delivered)
            throws IOException, org.eclipse.paho.client.mqttv3.MqttException {
        publishAck(client, id);
        JsonNode result;
        if (Files.isRegularFile(record)) {
            result = JSON.readTree(Files.readAllBytes(record));
        } else {
            var frame = JSON.readTree(Files.readAllBytes(accepted));
            result = executor.execute(frame.path(vendorA ? "commandType" : "kind").asText(),
                    frame.path(vendorA ? "payload" : "body"));
            write(id, record, JSON.writeValueAsBytes(result));
        }
        publishResult(client, id, result, delivered);
    }

    private void write(String id, Path destination, byte[] data) throws IOException {
        Path pending = Files.createTempFile(directory, id, ".tmp");
        try {
            Files.write(pending, data);
            try (var file = java.nio.channels.FileChannel.open(pending, java.nio.file.StandardOpenOption.WRITE)) {
                file.force(true);
            }
            Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    synchronized void resume(MqttClient client) throws IOException, org.eclipse.paho.client.mqttv3.MqttException {
        try (var records = Files.list(directory)) {
            for (Path accepted : records.filter(path -> path.getFileName().toString().matches("[0-9a-f-]{36}\\.accepted"))
                    .toList()) {
                String id = accepted.getFileName().toString().substring(0, 36);
                Path delivered = directory.resolve(id + ".delivered");
                if (!Files.exists(delivered)) {
                    finish(client, id, accepted, directory.resolve(id + ".json"), delivered);
                }
            }
        }
    }

    private void publishAck(MqttClient client, String id) throws IOException, org.eclipse.paho.client.mqttv3.MqttException {
        var payload = JSON.createObjectNode().put("commandId", id);
        client.publish("robot/" + device + "/command/ack",
                fullSequence == null ? JSON.writeValueAsBytes(identity(id))
                        : fullFrame(id, "ack", "COMMAND_ACK", payload), 1, false);
    }

    private void publishResult(MqttClient client, String id, JsonNode result, Path delivered)
            throws IOException, org.eclipse.paho.client.mqttv3.MqttException {
        var response = identity(id);
        response.set(vendorA ? "result" : "body", result);
        var payload = (com.fasterxml.jackson.databind.node.ObjectNode) result.deepCopy();
        payload.put("commandId", id);
        client.publish("robot/" + device + "/command/result",
                fullSequence == null ? JSON.writeValueAsBytes(response)
                        : fullFrame(id, "result", "COMMAND_RESULT", payload), 1, false);
        Files.write(delivered, new byte[0]);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode identity(String id) {
        return JSON.createObjectNode().put(vendorA ? "commandId" : "cid", id).put(vendorA ? "deviceId" : "id", device);
    }

    private byte[] fullFrame(String id, String suffix, String type, JsonNode payload) throws IOException {
        return protocol.uplink(device, fullSequence.next(), System.currentTimeMillis(), type, id + ":" + suffix, payload);
    }

    private static JsonNode simulate(String type, JsonNode payload) {
        var result = JSON.createObjectNode();
        if ("PING".equals(type)) {
            return result.put("success", true);
        }
        if (!"PATROL".equals(type) || !payload.path("points").isArray() || payload.path("points").isEmpty()) {
            return result.put("success", false);
        }
        var samples = result.putArray("points");
        double currentX = 0;
        double currentY = 0;
        for (var point : payload.path("points")) {
            if (!point.path("x").isNumber() || !point.path("y").isNumber() || !point.path("pointId").isTextual()) {
                return JSON.createObjectNode().put("success", false);
            }
            double targetX = point.path("x").asDouble();
            double targetY = point.path("y").asDouble();
            double distance = Math.hypot(targetX - currentX, targetY - currentY);
            currentX = targetX;
            currentY = targetY;
            samples.addObject().put("pointId", point.path("pointId").asText()).put("x", currentX)
                    .put("y", currentY).put("distance", distance)
                    .put("sample", Math.round((20 + Math.sin(currentX + currentY) * 3) * 100) / 100.0);
        }
        return result.put("success", true);
    }
}
