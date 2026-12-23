package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

interface DeviceAdapter {
    String SCHEMA_VERSION = "1.0";
    int FRAME_FIELDS = 9;

    String getProtocolType();

    Fields fields();

    record Fields(String messageId, String deviceId, String messageType, String timestamp, String sequence,
                  String traceId, String schemaVersion, String payload, String protocolType) {}

    default DeviceMessage normalizeMessage(JsonNode frame, String registeredId, DeviceMessage.MessageType type) {
        if (!frame.isObject() || frame.size() != FRAME_FIELDS) {
            throw new IllegalArgumentException("Expected a nine-field uplink");
        }
        Fields keys = fields();
        if (!registeredId.equals(text(frame, keys.deviceId()))
                || !getProtocolType().equals(text(frame, keys.protocolType()))) {
            throw new IllegalArgumentException("Uplink conflicts with device registration");
        }
        if (!type.name().equals(text(frame, keys.messageType()))
                || !SCHEMA_VERSION.equals(text(frame, keys.schemaVersion()))) {
            throw new IllegalArgumentException("Unsupported uplink type or version");
        }
        JsonNode body = frame.path(keys.payload());
        Map<String, Object> payload = Map.of();
        if (type == DeviceMessage.MessageType.TELEMETRY) {
            var battery = body.path("batteryLevel");
            if (!body.isObject() || body.size() != 1 || !battery.isIntegralNumber()
                    || !battery.canConvertToInt() || battery.intValue() < 0 || battery.intValue() > 100) {
                throw new IllegalArgumentException("Invalid battery telemetry");
            }
            payload = Map.of("batteryLevel", battery.intValue());
        } else if (!body.isObject() || !body.isEmpty()) {
            throw new IllegalArgumentException("Expected an empty heartbeat object");
        }
        return new DeviceMessage(text(frame, keys.messageId()), registeredId, type,
                positiveLong(frame, keys.timestamp()), positiveLong(frame, keys.sequence()), text(frame, keys.traceId()),
                SCHEMA_VERSION, payload, getProtocolType());
    }

    private static String text(JsonNode frame, String key) {
        String value = frame.path(key).textValue();
        if (value == null || value.isBlank() || value.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.SURROGATE)) {
            throw new IllegalArgumentException("Invalid uplink text field");
        }
        return value;
    }

    private static long positiveLong(JsonNode frame, String key) {
        JsonNode value = frame.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Invalid uplink integer field");
        }
        return value.longValue();
    }
}
