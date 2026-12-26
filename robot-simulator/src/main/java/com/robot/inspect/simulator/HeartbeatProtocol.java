package com.robot.inspect.simulator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.UUID;

public enum HeartbeatProtocol {
    MQTT_VENDOR_A("messageId", "deviceId", "messageType", "timestamp", "sequence", "traceId", "schemaVersion", "payload", "protocolType"),
    MQTT_VENDOR_B("mid", "id", "kind", "ts", "seq", "trace", "v", "body", "protocol");

    private static final ObjectMapper JSON = new ObjectMapper();
    private final String[] keys;

    HeartbeatProtocol(String... keys) {
        this.keys = keys;
    }

    byte[] encode(String deviceId, long sequence, long timestamp) throws JsonProcessingException {
        return encode(deviceId, sequence, timestamp, false);
    }

    byte[] telemetry(String deviceId, long sequence, long timestamp) throws JsonProcessingException {
        return encode(deviceId, sequence, timestamp, true);
    }

    private byte[] encode(String deviceId, long sequence, long timestamp, boolean telemetry) throws JsonProcessingException {
        var payload = JSON.createObjectNode();
        if (telemetry) {
            payload.put("batteryLevel", 100 - (int) (sequence % 101));
        }
        return uplink(deviceId, sequence, timestamp, telemetry ? "TELEMETRY" : "HEARTBEAT",
                UUID.randomUUID().toString(), payload);
    }

    byte[] uplink(String deviceId, long sequence, long timestamp, String type, String messageId,
                  com.fasterxml.jackson.databind.JsonNode payload) throws JsonProcessingException {
        var frame = JSON.createObjectNode();
        frame.put(keys[0], messageId);
        frame.put(keys[1], deviceId);
        frame.put(keys[2], type);
        frame.put(keys[3], timestamp);
        frame.put(keys[4], sequence);
        frame.put(keys[5], UUID.randomUUID().toString());
        frame.put(keys[6], "1.0");
        frame.set(keys[7], payload);
        frame.put(keys[8], name());
        return JSON.writeValueAsBytes(frame);
    }
}
