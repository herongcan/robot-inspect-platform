package com.robot.inspect.device;

import java.time.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeviceStatusTest {
    @Test void cachedAndRestoredSnapshotsRespectCredentialGenerationAndTimeout() {
        var time = Instant.parse("2026-12-22T00:00:00Z");
        var heartbeat = new HeartbeatWatermark("m", 1, 100, time);
        var snapshot = new DeviceStatus.Snapshot(3, heartbeat);
        var limit = Duration.ofSeconds(30);
        assertTrue(snapshot.online(3, time.plusSeconds(29), limit));
        assertFalse(snapshot.online(4, time.plusSeconds(1), limit));
        assertFalse(snapshot.online(3, time.plusSeconds(30), limit));
    }
}
