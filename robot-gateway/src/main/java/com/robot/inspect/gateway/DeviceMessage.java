package com.robot.inspect.gateway;

import java.util.Map;

public record DeviceMessage(String messageId, String deviceId, MessageType messageType, long timestamp,
                            long sequence, String traceId, String schemaVersion, Map<String, Object> payload,
                            String protocolType) {
    public enum MessageType {
        HEARTBEAT("heartbeat"), TELEMETRY("telemetry"), DEVICE_STATUS("status"), DEVICE_EVENT("event"),
        COMMAND_ACK("command/ack"), COMMAND_RESULT("command/result");

        final String suffix;

        MessageType(String suffix) {
            this.suffix = suffix;
        }
    }

    public DeviceMessage {
        payload = Map.copyOf(payload);
    }
}
