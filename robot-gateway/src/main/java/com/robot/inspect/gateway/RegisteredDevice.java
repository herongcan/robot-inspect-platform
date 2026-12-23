package com.robot.inspect.gateway;

public record RegisteredDevice(String deviceId, String protocolType, boolean enabled, boolean credentialValid) {
    private static final String RESERVED_IDENTITY = "__rejected_identity__";

    boolean accepts(String topic, DeviceMessage.MessageType type) {
        return enabled && credentialValid && deviceId != null && !deviceId.isBlank()
                && !RESERVED_IDENTITY.equals(deviceId) && deviceId.chars().noneMatch(Character::isISOControl)
                && !deviceId.contains("/") && !deviceId.contains("+") && !deviceId.contains("#")
                && ("robot/" + deviceId + "/" + type.name().toLowerCase(java.util.Locale.ROOT)).equals(topic);
    }
}
