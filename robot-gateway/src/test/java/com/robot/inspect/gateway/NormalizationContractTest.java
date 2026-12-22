package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class NormalizationContractTest {
    private static final String TOPIC = "robot/r-01/heartbeat";
    private static final String FRAME_A = """
            {"messageId":"msg-7","deviceId":"r-01","messageType":"HEARTBEAT","timestamp":1797781507123,
             "sequence":4294967297,"traceId":"trace-1","schemaVersion":"1.0","payload":{},"protocolType":"MQTT_VENDOR_A"}
            """;
    private static final String FRAME_B = """
            {"protocol":"MQTT_VENDOR_B","body":{},"v":"1.0","trace":"trace-1","seq":4294967297,
             "ts":1797781507123,"kind":"HEARTBEAT","id":"r-01","mid":"msg-7"}
            """;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DeviceAdapterRegistry registry = new DeviceAdapterRegistry(
            List.of(new SimulatorDeviceAdapter(), new MqttDeviceAdapter()));

    private RegisteredDevice registered(String protocol) {
        return new RegisteredDevice("r-01", protocol, true, true);
    }

    @Test
    void normalizesEveryFieldAndPreservesIdsOnRedelivery() throws Exception {
        for (String frame : List.of(FRAME_A, FRAME_B)) {
            String protocol = frame.equals(FRAME_A) ? "MQTT_VENDOR_A" : "MQTT_VENDOR_B";
            var device = registered(protocol);
            var result = registry.decodeHeartbeat(device, TOPIC, frame.getBytes(UTF_8));
            assertEquals(JSON.readTree(FRAME_A.replace("MQTT_VENDOR_A", protocol)), JSON.valueToTree(result));
            assertEquals(result, registry.decodeHeartbeat(device, TOPIC, frame.getBytes(UTF_8)));
        }
    }

    @Test
    void onlyTrustedEnabledRegisteredIdentityAndExactTopicMayRoute() {
        reject(null, TOPIC, FRAME_A);
        reject(new RegisteredDevice("r-01", "MQTT_VENDOR_A", false, true), TOPIC, FRAME_A);
        reject(new RegisteredDevice("r-01", "MQTT_VENDOR_A", true, false), TOPIC, FRAME_A);
        for (String protocol : new String[]{null, "", "MQTT_VENDOR_B", "mqtt_vendor_a", "private-input"}) {
            reject(registered(protocol), TOPIC, FRAME_A);
        }
        var device = registered("MQTT_VENDOR_A");
        reject(device, null, FRAME_A);
        for (String topic : List.of("robot/r-02/heartbeat", "robot/r-01/telemetry", TOPIC + "/", "/" + TOPIC,
                "robot/+/heartbeat", "robot/r-01/heartbeat/extra", "robot/r-01/HEARTBEAT")) {
            reject(device, topic, FRAME_A);
        }
        for (String id : List.of("", " ", "#", "+", "bad/id", "__rejected_identity__")) {
            reject(new RegisteredDevice(id, "MQTT_VENDOR_A", true, true), TOPIC.replace("r-01", id), FRAME_A.replace("r-01", id));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void refusesEveryOmittedNullOrExtraKeyAndMixedSchemas(boolean vendorB) throws Exception {
        String frame = vendorB ? FRAME_B : FRAME_A;
        var device = registered(vendorB ? "MQTT_VENDOR_B" : "MQTT_VENDOR_A");
        ObjectNode original = (ObjectNode) JSON.readTree(frame);
        for (var entry : original.properties()) {
            ObjectNode copy = original.deepCopy();
            copy.remove(entry.getKey());
            reject(device, TOPIC, copy.toString());
            reject(device, TOPIC, copy.putNull(entry.getKey()).toString());
            reject(device, TOPIC, copy.put("unknown", "private-input").toString());
        }
        reject(device, TOPIC, original.put("extra", 0).toString());
        reject(device, TOPIC, vendorB ? FRAME_A.replace("VENDOR_A", "VENDOR_B") : FRAME_B.replace("VENDOR_B", "VENDOR_A"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsConflictsAndWrongJsonTypes(boolean vendorB) {
        String frame = vendorB ? FRAME_B : FRAME_A;
        var device = registered(vendorB ? "MQTT_VENDOR_B" : "MQTT_VENDOR_A");
        reject(device, TOPIC, frame.replace("r-01", "r-02"));
        reject(device, TOPIC, frame.replace("HEARTBEAT", "COMMAND_ACK"));
        reject(device, TOPIC, frame.replace(device.protocolType(), vendorB ? "MQTT_VENDOR_A" : "MQTT_VENDOR_B"));
        for (String invalid : List.of("\"2.0\"", "1.0", "1", "true")) {
            reject(device, TOPIC, frame.replace("\"1.0\"", invalid));
        }
        for (String invalid : List.of("[]", "{\"extra\":true}", "\"{}\"")) {
            reject(device, TOPIC, frame.replace("{}", invalid));
        }
        for (String invalid : List.of("\" \"", "123", "true", "\"abc\\n\"", "\"\\uD800\"")) {
            reject(device, TOPIC, frame.replace("\"msg-7\"", invalid));
            reject(device, TOPIC, frame.replace("\"trace-1\"", invalid));
        }
        for (String invalid : List.of("0", "-1", "1.0", "1e3", "\"123\"", "false", "9223372036854775808")) {
            reject(device, TOPIC, frame.replace("1797781507123", invalid));
            reject(device, TOPIC, frame.replace("4294967297", invalid));
        }
    }

    @Test
    void refusesMalformedUtf8DuplicateKeysAndTrailingDocumentsWithoutLeakingContent() {
        var device = registered("MQTT_VENDOR_A");
        for (String invalid : List.of("", "null", "[]", "{private-input", FRAME_A + "{}", FRAME_A + " private-input",
                FRAME_A.replace("\"deviceId\":", "\"deviceId\":\"private-input\",\"deviceId\":"))) {
            reject(device, TOPIC, invalid);
        }
        byte[] malformed = FRAME_A.getBytes(UTF_8);
        malformed[FRAME_A.indexOf("msg-7")] = (byte) 0xff;
        assertThrows(IllegalArgumentException.class, () -> registry.decodeHeartbeat(device, TOPIC, malformed));
        assertThrows(IllegalArgumentException.class, () -> registry.decodeHeartbeat(device, TOPIC, null));
    }

    private void reject(RegisteredDevice device, String topic, String frame) {
        var failure = assertThrows(IllegalArgumentException.class,
                () -> registry.decodeHeartbeat(device, topic, frame.getBytes(UTF_8)));
        assertFalse(failure.getMessage().contains("private-input"));
        assertNull(failure.getCause());
    }
}
