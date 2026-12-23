package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class IngressTest {
    private final DeviceAdapterRegistry registry = new DeviceAdapterRegistry(
            List.of(new MqttDeviceAdapter(), new SimulatorDeviceAdapter()));

    @Test void receiptSurvivesRestartAndDistinguishesReusedPacketIds(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var bytes = "first".getBytes(StandardCharsets.UTF_8);
        var receipt = new IngressReceipt(directory, 12);
        assertEquals(17, receipt.receive("a", bytes, 17));
        var reopened = new IngressReceipt(directory, 12);
        assertEquals(17, reopened.receive("a", bytes, 999));
        assertEquals(1000, reopened.receive("b", bytes, 1000));
        reopened.complete();
        assertEquals(1001, reopened.receive("b", bytes, 1001));
    }

    @Test void telemetryCannotImpersonateHeartbeat() {
        var device = new RegisteredDevice("r1", "MQTT_VENDOR_B", true, true);
        var bytes = """
                {"mid":"m","id":"r1","kind":"TELEMETRY","ts":100,"seq":2,"trace":"t","v":"1.0",
                "body":{"batteryLevel":82},"protocol":"MQTT_VENDOR_B"}
                """.getBytes(StandardCharsets.UTF_8);
        var msg = registry.decodeUplink(device, "robot/r1/telemetry", bytes);
        assertEquals(82, msg.payload().get("batteryLevel"));
        for (var topic : List.of("robot/r1/heartbeat", "robot/r2/telemetry", "robot/r1/status")) {
            assertThrows(IllegalArgumentException.class, () -> registry.decodeUplink(device, topic, bytes));
        }
    }
}
