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
            boolean level = body.has("batteryLevel");
            boolean position = body.has("x") || body.has("y") || body.has("theta");
            boolean metric = body.has("metric") || body.has("unit") || body.has("value");
            int expected = (level ? 1 : 0) + (position ? 3 : 0) + (metric ? 3 : 0)
                    + (body.has("charging") ? 1 : 0);
            if (!body.isObject() || expected == 0 || body.size() != expected
                    || (level && (!battery.isIntegralNumber() || !battery.canConvertToInt()
                        || battery.intValue() < 0 || battery.intValue() > 100))
                    || (body.has("charging") && (!level || !body.path("charging").isBoolean()))
                    || (position && (!number(body, "x") || !number(body, "y") || !number(body, "theta")))
                    || (metric && (!body.path("metric").asText().matches("[a-z][a-z0-9_]{0,31}")
                        || java.util.List.of("battery", "position").contains(body.path("metric").asText())
                        || !body.path("unit").asText().matches("[A-Za-z0-9%_/-]{1,16}") || !number(body, "value")))) {
                throw new IllegalArgumentException("Invalid telemetry payload");
            }
            payload = JSON.convertValue(body, new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {});
        } else {
            if (!body.isObject()) {
                throw new IllegalArgumentException("Expected payload object");
            }
            switch (type) {
                case HEARTBEAT -> {
                    if (!body.isEmpty()) throw new IllegalArgumentException("Unexpected heartbeat payload");
                }
                case DEVICE_STATUS -> text(body, "runningStatus");
                case DEVICE_EVENT -> text(body, "eventType");
                case COMMAND_ACK, COMMAND_RESULT -> {
                    if (!text(body, "commandId").matches("[0-9a-f-]{36}")
                            || (type == DeviceMessage.MessageType.COMMAND_RESULT && !body.path("success").isBoolean())) {
                        throw new IllegalArgumentException("Invalid command feedback");
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported uplink");
            }
            payload = JSON.convertValue(body,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
        }
        return new DeviceMessage(text(frame, keys.messageId()), registeredId, type,
                positiveLong(frame, keys.timestamp()), positiveLong(frame, keys.sequence()), text(frame, keys.traceId()),
                SCHEMA_VERSION, payload, getProtocolType());
    }

    com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private static boolean number(JsonNode body, String field) {
        var value = body.path(field);
        return value.isNumber() && Double.isFinite(value.asDouble());
    }

    private static String text(JsonNode frame, String key) {
        String value = frame.path(key).textValue();
        if (value == null || value.isBlank() || value.length() > 128 || value.codePoints().anyMatch(codePoint ->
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
