package com.robot.inspect.device;

import com.robot.inspect.common.device.DeviceBroker.Action;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class DeviceModels {
    private DeviceModels() {}

    public static final class Conflict extends RuntimeException {}
    public static final class Missing extends RuntimeException {}
    public record Actor(String userId, String traceId) {}

    public record Capability(String capabilityCode, String capabilityValue) {
        public Capability {
            required(capabilityCode, 64);
            required(capabilityValue, 255);
        }
    }

    public record Registration(String deviceName, String deviceType, String manufacturer, String model,
                               String protocolType, String protocolVersion, String mapId, List<Capability> capabilities) {
        public Registration {
            required(deviceName, 128);
            required(deviceType, 32);
            required(manufacturer, 128);
            required(model, 128);
            optional(mapId, 64);
            required(protocolType, 32);
            if (!Set.of("MQTT_VENDOR_A", "MQTT_VENDOR_B").contains(protocolType) || !"1.0".equals(protocolVersion)) {
                throw new IllegalArgumentException("Unsupported protocol");
            }
            capabilities = capabilities == null ? List.of() : checked(capabilities);
        }
    }

    public record Edit(Integer version, String deviceName, String manufacturer, String model, String mapId,
                       List<Capability> capabilities) {
        public Edit {
            if (version == null || version < 0 || deviceName == null && manufacturer == null && model == null
                    && mapId == null && capabilities == null) {
                throw new IllegalArgumentException("Expected version and editable fields required");
            }
            optional(deviceName, 128);
            optional(manufacturer, 128);
            optional(model, 128);
            optional(mapId, 64);
            if (capabilities != null) {
                capabilities = checked(capabilities);
            }
        }
    }

    public record Profile(String deviceId, String deviceName, String deviceType, String manufacturer, String model,
                          String protocolType, String protocolVersion, String mapId, boolean enabled, int version,
                          String onlineStatus, String runningStatus, String credentialStatus, int credentialVersion,
                          Instant credentialCreatedAt, Instant credentialRotatedAt, List<Capability> capabilities) {}
    public record Listing(long total, List<Profile> records) {}
    public record Access(String deviceId, boolean enabled, String credentialStatus, int credentialVersion,
                         int version, String pendingOperationId) {
        void requireFree() {
            if (pendingOperationId != null) {
                throw new Conflict();
            }
        }
    }
    public record AccessView(String deviceId, boolean enabled, String credentialStatus, int credentialVersion) {}
    public record Delivery(String deviceId, String deviceSecret, int credentialVersion) {
        @Override
        public String toString() {
            return "DeviceDelivery[redacted]";
        }
    }

    public record Operation(String operationId, String deviceId, Action action, Actor actor, int expectedVersion,
                            String priorStatus, int attempt, boolean lateWriteRisk) {
        public boolean issuesSecret() {
            return action == Action.REGISTER || action == Action.ROTATE;
        }
    }

    private static List<Capability> checked(List<Capability> items) {
        var seen = new HashSet<String>();
        for (var item : items) {
            if (item == null || !seen.add(item.capabilityCode())) {
                throw new IllegalArgumentException("Invalid or duplicate capability");
            }
        }
        return List.copyOf(items);
    }

    static void optional(String value, int max) {
        if (value != null) {
            required(value, max);
        }
    }

    static void required(String value, int max) {
        if (value == null || value.isBlank() || value.codePointCount(0, value.length()) > max) {
            throw new IllegalArgumentException("Invalid field");
        }
    }
}
