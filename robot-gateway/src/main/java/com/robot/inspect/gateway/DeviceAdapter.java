package com.robot.inspect.gateway;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

interface DeviceAdapter {
    String SCHEMA_VERSION = "1.0";
    int HEARTBEAT_FIELDS = 9;

    String getProtocolType();

    Fields fields();

    record Fields(String messageId, String deviceId, String messageType, String timestamp, String sequence,
                  String traceId, String schemaVersion, String payload, String protocolType) {}

    default DeviceMessage normalizeMessage(JsonNode frame, String registeredId) {
        if (!frame.isObject() || frame.size() != HEARTBEAT_FIELDS) {
            throw new IllegalArgumentException("Expected a nine-field heartbeat");
        }
        Fields keys = fields();
        if (!registeredId.equals(text(frame, keys.deviceId()))
                || !getProtocolType().equals(text(frame, keys.protocolType()))) {
            throw new IllegalArgumentException("Heartbeat conflicts with device registration");
        }
        if (!DeviceMessage.MessageType.HEARTBEAT.name().equals(text(frame, keys.messageType()))
                || !SCHEMA_VERSION.equals(text(frame, keys.schemaVersion()))) {
            throw new IllegalArgumentException("Unsupported heartbeat type or version");
        }
        JsonNode body = frame.path(keys.payload());
        if (!body.isObject() || !body.isEmpty()) {
            throw new IllegalArgumentException("Expected an empty heartbeat object");
        }
        return new DeviceMessage(text(frame, keys.messageId()), registeredId, DeviceMessage.MessageType.HEARTBEAT,
                positiveLong(frame, keys.timestamp()), positiveLong(frame, keys.sequence()), text(frame, keys.traceId()),
                SCHEMA_VERSION, Map.of(), getProtocolType());
    }

    private static String text(JsonNode frame, String key) {
        String value = frame.path(key).textValue();
        if (value == null || value.isBlank() || value.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.SURROGATE)) {
            throw new IllegalArgumentException("Invalid heartbeat text field");
        }
        return value;
    }

    private static long positiveLong(JsonNode frame, String key) {
        JsonNode value = frame.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Invalid heartbeat integer field");
        }
        return value.longValue();
    }
}
