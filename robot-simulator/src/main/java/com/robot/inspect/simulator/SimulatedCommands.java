package com.robot.inspect.simulator;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import org.eclipse.paho.client.mqttv3.MqttClient;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class SimulatedCommands {
    private static final System.Logger LOG = System.getLogger(SimulatedCommands.class.getName());
    @FunctionalInterface
    interface Executor {
        JsonNode execute(String type, JsonNode payload);
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectReader COMMAND_READER = JSON.reader()
            .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final String device;
    private final boolean vendorA;
    private final Path directory;
    private final Executor executor;
    private final HeartbeatProtocol protocol;
    private final SequenceStore fullSequence;
    private final boolean suppressFirstAck;
    private final int firstAckDelayMillis;
    private boolean firstAckFaultUsed;

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, SequenceStore sequence, boolean full)
            throws IOException {
        this(config, device, (type, payload) -> simulate(type, payload, device.failPointId()), full ? sequence : null);
    }

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device) throws java.io.IOException {
        this(config, device, null, false);
    }

    SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, Executor executor) throws java.io.IOException {
        this(config, device, executor, null);
    }

    private SimulatedCommands(SimulatorConfig config, SimulatorConfig.Device device, Executor executor,
                              SequenceStore fullSequence) throws IOException {
        this.device = device.deviceId();
        this.protocol = device.protocolType();
        this.fullSequence = fullSequence;
        this.suppressFirstAck = device.suppressFirstAck();
        this.firstAckDelayMillis = device.firstAckDelayMillis();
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
            frame = COMMAND_READER.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return;
        }
        if (frame == null || !frame.isObject()) {
            return;
        }
        String id = frame.path(vendorA ? "commandId" : "cid").asText();
        String deviceKey = vendorA ? "deviceId" : "id";
        if (!id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || !device.equals(frame.path(deviceKey).asText()) || !validCommand(frame)) {
            return;
        }
        Path record = directory.resolve(id + ".json");
        Path delivered = directory.resolve(id + ".delivered");
        Path accepted = directory.resolve(id + ".accepted");
        boolean newCommand = !Files.isRegularFile(accepted) && !Files.isRegularFile(record);
        if (newCommand && expired(frame)) {
            return;
        }
        if (!Files.isRegularFile(accepted)) {
            write(id, accepted, JSON.writeValueAsBytes(JSON.createObjectNode().set("frame", frame)));
        }
        finish(client, id, accepted, record, delivered, newCommand);
    }

    private boolean validCommand(JsonNode frame) {
        var expiry = frame.path(vendorA ? "expiresAt" : "exp");
        var type = frame.path(vendorA ? "commandType" : "kind");
        var payload = frame.path(vendorA ? "payload" : "body");
        if (!expiry.isIntegralNumber() || !expiry.canConvertToLong()
                || !type.isTextual() || !type.textValue().matches("[A-Z][A-Z0-9_]{0,31}") || !payload.isObject()) {
            return false;
        }
        return !"PATROL".equals(type.textValue()) || validPoints(payload.path("points"));
    }

    private static boolean validPoints(JsonNode points) {
        if (!points.isArray() || points.isEmpty()) return false;
        for (var point : points) {
            if (!point.path("pointId").isTextual() || point.path("pointId").textValue().isBlank()
                    || !finiteCoordinate(point.path("x")) || !finiteCoordinate(point.path("y"))) {
                return false;
            }
        }
        return true;
    }

    private static boolean finiteCoordinate(JsonNode value) {
        return value.isNumber() && Double.isFinite(value.doubleValue());
    }

    private boolean expired(JsonNode frame) {
        return frame.path(vendorA ? "expiresAt" : "exp").longValue() <= System.currentTimeMillis();
    }

    private void finish(MqttClient client, String id, Path accepted, Path record, Path delivered, boolean newCommand)
            throws IOException, org.eclipse.paho.client.mqttv3.MqttException {
        Path started = directory.resolve(id + ".started");
        boolean hasResult = Files.isRegularFile(record);
        JsonNode frame = hasResult ? null : JSON.readTree(Files.readAllBytes(accepted)).path("frame");
        if (!hasResult && (Files.exists(started) || !frame.isObject())) {
            LOG.log(System.Logger.Level.WARNING, "Command outcome unresolved deviceId={0} commandId={1}", device, id);
            return;
        }
        if (!hasResult && expired(frame)) return;
        boolean acknowledge = shouldAcknowledge(newCommand);
        if (!hasResult && expired(frame)) return;
        if (acknowledge) {
            publishAck(client, id);
        }
        JsonNode result;
        if (hasResult) {
            result = JSON.readTree(Files.readAllBytes(record));
        } else {
            write(id, started, new byte[0]);
            result = executor.execute(frame.path(vendorA ? "commandType" : "kind").asText(),
                    frame.path(vendorA ? "payload" : "body"));
            write(id, record, JSON.writeValueAsBytes(result));
        }
        publishResult(client, id, result, delivered);
    }

    private boolean shouldAcknowledge(boolean newCommand) throws IOException {
        if (!newCommand || firstAckFaultUsed) return true;
        firstAckFaultUsed = true;
        if (suppressFirstAck) return false;
        if (firstAckDelayMillis > 0) {
            try {
                Thread.sleep(firstAckDelayMillis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Simulated command ACK delay interrupted", interrupted);
            }
        }
        return true;
    }

    private void write(String id, Path destination, byte[] data) throws IOException {
        Path pending = Files.createTempFile(directory, id, ".tmp");
        try {
            Files.write(pending, data);
            try (var file = java.nio.channels.FileChannel.open(pending, java.nio.file.StandardOpenOption.WRITE)) {
                file.force(true);
            }
            Files.move(pending, destination, StandardCopyOption.ATOMIC_MOVE);
            try (var parent = java.nio.channels.FileChannel.open(directory, java.nio.file.StandardOpenOption.READ)) {
                parent.force(true);
            }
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
                    finish(client, id, accepted, directory.resolve(id + ".json"), delivered, false);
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
        write(id, delivered, new byte[0]);
    }

    private com.fasterxml.jackson.databind.node.ObjectNode identity(String id) {
        return JSON.createObjectNode().put(vendorA ? "commandId" : "cid", id).put(vendorA ? "deviceId" : "id", device);
    }

    private byte[] fullFrame(String id, String suffix, String type, JsonNode payload) throws IOException {
        return protocol.uplink(device, fullSequence.next(), System.currentTimeMillis(), type, id + ":" + suffix, payload);
    }

    private static JsonNode simulate(String type, JsonNode payload, String failPointId) {
        var result = JSON.createObjectNode();
        if ("PING".equals(type)) {
            return result.put("success", true);
        }
        if (!"PATROL".equals(type) || !validPoints(payload.path("points"))) {
            return result.put("success", false);
        }
        var samples = result.putArray("points");
        double currentX = 0;
        double currentY = 0;
        for (var point : payload.path("points")) {
            String pointId = point.path("pointId").textValue();
            if (pointId.equals(failPointId)) {
                return JSON.createObjectNode().put("success", false).put("failedPointId", pointId);
            }
            double targetX = point.path("x").asDouble();
            double targetY = point.path("y").asDouble();
            double distance = Math.hypot(targetX - currentX, targetY - currentY);
            currentX = targetX;
            currentY = targetY;
            samples.addObject().put("pointId", pointId).put("x", currentX)
                    .put("y", currentY).put("distance", distance)
                    .put("sample", Math.round((20 + Math.sin(currentX + currentY) * 3) * 100) / 100.0);
        }
        return result.put("success", true);
    }
}
