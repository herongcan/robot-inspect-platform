package com.robot.inspect.gateway;

import org.springframework.stereotype.Component;

@Component
final class SimulatorDeviceAdapter implements DeviceAdapter {
    static final String PROTOCOL = "MQTT_VENDOR_B";
    private static final Fields FIELDS = new Fields("mid", "id", "kind", "ts", "seq", "trace", "v", "body", "protocol");

    @Override
    public String getProtocolType() {
        return PROTOCOL;
    }

    @Override
    public Fields fields() {
        return FIELDS;
    }
}
