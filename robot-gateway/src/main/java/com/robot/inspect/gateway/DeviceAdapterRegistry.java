package com.robot.inspect.gateway;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public final class DeviceAdapterRegistry {
    private static final Set<String> REQUIRED = Set.of(MqttDeviceAdapter.PROTOCOL, SimulatorDeviceAdapter.PROTOCOL);
    private static final ObjectReader READER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build().readerFor(JsonNode.class);
    private final Map<String, DeviceAdapter> adapters;

    DeviceAdapterRegistry(List<DeviceAdapter> candidates) {
        var index = new HashMap<String, DeviceAdapter>();
        for (DeviceAdapter adapter : candidates) {
            String protocol = adapter.getProtocolType();
            if (protocol == null || !REQUIRED.contains(protocol)) {
                throw new IllegalStateException("Unknown device adapter");
            }
            if (index.putIfAbsent(protocol, adapter) != null) {
                throw new IllegalStateException("Duplicate device adapter");
            }
        }
        if (!index.keySet().equals(REQUIRED)) {
            throw new IllegalStateException("Missing device adapter");
        }
        adapters = Map.copyOf(index);
    }

    DeviceAdapter require(String protocol) {
        DeviceAdapter adapter = protocol == null ? null : adapters.get(protocol);
        if (adapter == null) {
            throw new IllegalArgumentException("Unsupported registered protocol");
        }
        return adapter;
    }

    public DeviceMessage decodeHeartbeat(RegisteredDevice device, String topic, byte[] payload) {
        return decode(device, topic, payload, DeviceMessage.MessageType.HEARTBEAT);
    }

    public DeviceMessage decodeUplink(RegisteredDevice device, String topic, byte[] payload) {
        for (var type : DeviceMessage.MessageType.values()) {
            if (device != null && device.accepts(topic, type)) {
                return decode(device, topic, payload, type);
            }
        }
        throw new IllegalArgumentException("Unauthorized device or uplink topic");
    }

    private DeviceMessage decode(RegisteredDevice device, String topic, byte[] payload, DeviceMessage.MessageType type) {
        if (device == null || !device.accepts(topic, type)) {
            throw new IllegalArgumentException("Unauthorized device or uplink topic");
        }
        DeviceAdapter adapter = require(device.protocolType());
        return adapter.normalizeMessage(parseMessage(payload), device.deviceId(), type);
    }

    static JsonNode parseMessage(byte[] payload) {
        if (payload == null || payload.length == 0 || payload.length > 262144) {
            throw new IllegalArgumentException("Missing uplink");
        }
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
            return READER.readValue(json);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Malformed uplink JSON");
        }
    }
}
