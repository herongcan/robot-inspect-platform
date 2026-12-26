package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class FullUplinkTest {
    @Test
    void normalizesEachTypeForBothProtocols() throws Exception {
        var registry = new DeviceAdapterRegistry(List.of(new MqttDeviceAdapter(), new SimulatorDeviceAdapter()));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var types = Map.of("heartbeat", "HEARTBEAT", "telemetry", "TELEMETRY", "status", "DEVICE_STATUS",
                "event", "DEVICE_EVENT", "command/ack", "COMMAND_ACK", "command/result", "COMMAND_RESULT");
        for (String protocol : List.of("MQTT_VENDOR_A", "MQTT_VENDOR_B")) {
            var device = new RegisteredDevice("robot-id", protocol, true, true);
            var fields = registry.require(protocol).fields();
            for (var entry : types.entrySet()) {
                var payload = json.createObjectNode();
                switch (entry.getKey()) {
                    case "telemetry" -> payload.put("batteryLevel", 81);
                    case "status" -> payload.put("runningStatus", "IDLE");
                    case "event" -> payload.put("eventType", "BOOT");
                    case "command/ack" -> payload.put("commandId", "00000000-0000-0000-0000-000000000001");
                    case "command/result" -> payload.put("commandId", "00000000-0000-0000-0000-000000000001")
                            .put("success", true);
                    default -> { }
                }
                var frame = json.createObjectNode().put(fields.messageId(), "m1").put(fields.deviceId(), "robot-id")
                        .put(fields.messageType(), entry.getValue()).put(fields.timestamp(), 100)
                        .put(fields.sequence(), 7).put(fields.traceId(), "trace")
                        .put(fields.schemaVersion(), "1.0").put(fields.protocolType(), protocol);
                frame.set(fields.payload(), payload);
                byte[] bytes = frame.toString().getBytes(UTF_8);
                var result = registry.decodeUplink(device, "robot/robot-id/" + entry.getKey(), bytes);
                assertEquals("m1", result.messageId());
                assertEquals("robot-id", result.deviceId());
                assertEquals(entry.getValue(), result.messageType().name());
                assertEquals(100, result.timestamp());
                assertEquals(7, result.sequence());
                assertEquals("trace", result.traceId());
                assertEquals("1.0", result.schemaVersion());
                assertEquals(payload, json.valueToTree(result.payload()));
                assertEquals(protocol, result.protocolType());
                assertThrows(IllegalArgumentException.class,
                        () -> registry.decodeUplink(device, "robot/wrong/" + entry.getKey(), bytes));
            }
        }
    }
}
