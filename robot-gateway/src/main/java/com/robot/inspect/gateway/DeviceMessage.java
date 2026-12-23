package com.robot.inspect.gateway;

import java.util.Map;

public record DeviceMessage(String messageId, String deviceId, MessageType messageType, long timestamp,
                            long sequence, String traceId, String schemaVersion, Map<String, Object> payload,
                            String protocolType) {
    public enum MessageType { HEARTBEAT, TELEMETRY }

    public DeviceMessage {
        payload = Map.copyOf(payload);
    }
}
