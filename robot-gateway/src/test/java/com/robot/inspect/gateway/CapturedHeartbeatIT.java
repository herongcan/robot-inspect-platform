package com.robot.inspect.gateway;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CapturedHeartbeatIT {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private record Capture(String deviceId, String protocolType, String topic, String payloadBase64, JsonNode expected) {}

    @Test
    void normalizesTwoDevicesAcrossBothStartsAndRejectsSwappedIdentities() throws Exception {
        String file = System.getenv("ROBOT_CAPTURE_FILE");
        assertTrue(file != null && !file.isBlank(), "Set ROBOT_CAPTURE_FILE to the real UTF-8 MQTT capture JSONL");
        var lines = Files.readAllLines(Path.of(file), StandardCharsets.UTF_8);
        assertEquals(4, lines.size(), "Expected two devices per start, two starts");
        var devices = new HashMap<String, RegisteredDevice>();
        var sequences = new HashMap<String, Long>();
        try (var context = new AnnotationConfigApplicationContext(DeviceAdapterRegistry.class,
                MqttDeviceAdapter.class, SimulatorDeviceAdapter.class)) {
            var registry = context.getBean(DeviceAdapterRegistry.class);
            for (int start = 0; start < 2; start++) {
                var seen = new HashSet<String>();
                for (int index = 0; index < 2; index++) {
                    var capture = JSON.readValue(lines.get(2 * start + index), Capture.class);
                    var device = new RegisteredDevice(capture.deviceId(), capture.protocolType(), true, true);
                    assertTrue(seen.add(device.deviceId()), "Duplicate device in same start");
                    if (start == 0) {
                        devices.put(device.deviceId(), device);
                    } else {
                        assertEquals(devices.get(device.deviceId()), device, "Registration changed across starts");
                    }
                    byte[] bytes = Base64.getDecoder().decode(capture.payloadBase64());
                    var decoded = registry.decodeHeartbeat(device, capture.topic(), bytes);
                    JsonNode actual = JSON.readTree(JSON.writeValueAsBytes(decoded));
                    assertTrue(capture.expected().isObject());
                    assertEquals(9, capture.expected().size());
                    assertEquals(9, actual.size());
                    for (var field : capture.expected().properties()) {
                        assertEquals(field.getValue(), actual.required(field.getKey()), field.getKey());
                    }
                    assertTrue(decoded.sequence() > sequences.getOrDefault(device.deviceId(), 0L),
                            "Sequence did not increase across restarts");
                    sequences.put(device.deviceId(), decoded.sequence());
                }
            }
            assertEquals(2, devices.size());
            assertEquals(Set.of("MQTT_VENDOR_A", "MQTT_VENDOR_B"),
                    new HashSet<>(devices.values().stream().map(RegisteredDevice::protocolType).toList()));
            for (String line : lines) {
                var capture = JSON.readValue(line, Capture.class);
                var other = devices.values().stream().filter(device -> !device.deviceId().equals(capture.deviceId()))
                        .findFirst().orElseThrow();
                byte[] bytes = Base64.getDecoder().decode(capture.payloadBase64());
                assertThrows(IllegalArgumentException.class, () -> registry.decodeHeartbeat(other, capture.topic(), bytes));
                var sameFormat = new RegisteredDevice(other.deviceId(), capture.protocolType(), true, true);
                String otherTopic = "robot/" + other.deviceId() + "/heartbeat";
                assertThrows(IllegalArgumentException.class, () -> registry.decodeHeartbeat(sameFormat, otherTopic, bytes));
            }
        }
    }
}
