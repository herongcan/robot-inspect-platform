package com.robot.inspect.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HeartbeatFaultTest {
    @Test void telemetryUsesItsOwnTypeAndPayload() throws Exception {
        for (var protocol : HeartbeatProtocol.values()) {
            var frame = new ObjectMapper().readTree(protocol.telemetry("r1", 12, 123));
            boolean a = protocol == HeartbeatProtocol.MQTT_VENDOR_A;
            assertEquals("TELEMETRY", frame.path(a ? "messageType" : "kind").asText());
            assertTrue(frame.path(a ? "payload" : "body").path("batteryLevel").isInt());
        }
    }
}
