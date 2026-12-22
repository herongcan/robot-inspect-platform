package com.robot.inspect.gateway;

import org.springframework.stereotype.Component;

@Component
final class MqttDeviceAdapter implements DeviceAdapter {
    static final String PROTOCOL = "MQTT_VENDOR_A";
    private static final Fields FIELDS = new Fields("messageId", "deviceId", "messageType", "timestamp",
            "sequence", "traceId", "schemaVersion", "payload", "protocolType");

    @Override
    public String getProtocolType() {
        return PROTOCOL;
    }

    @Override
    public Fields fields() {
        return FIELDS;
    }
}
