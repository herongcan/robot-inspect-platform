package com.robot.inspect.device;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class HeartbeatWatermarkTest {
    private final Instant start = Instant.parse("2026-12-22T00:00:00Z");
    private final HeartbeatWatermark first = new HeartbeatWatermark("a", 2, 100, start);

    @Test void telemetryCannotExtendHeartbeatDeadline() {
        var timeout = Duration.ofSeconds(30);
        assertTrue(first.online(start.plusMillis(29999), timeout));
        assertFalse(first.online(start.plusSeconds(30), timeout));
        assertFalse(first.online(start.plusSeconds(8), Duration.ofSeconds(7)));
        assertFalse(first.online(start.minusMillis(1), timeout));
    }

    @Test void rejectReplayAndIndependentRegressions() {
        var later = start.plusSeconds(40);
        assertFalse(first.accepts(new HeartbeatWatermark("a", 3, 101, later)));
        assertFalse(first.accepts(new HeartbeatWatermark("b", 2, 101, later)));
        assertFalse(first.accepts(new HeartbeatWatermark("b", 3, 99, later)));
        assertFalse(first.accepts(new HeartbeatWatermark("b", 3, 101, start.minusMillis(1))));
        assertTrue(first.accepts(new HeartbeatWatermark("b", 3, 101, later)));
    }
}
