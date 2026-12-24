package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CommandPublicationTest {
    private final Instant now = Instant.parse("2026-12-23T00:00:00Z");
    private final Clock clock = Clock.fixed(now, ZoneOffset.UTC);

    @Test
    void rejectsExpiredAndFencedClaimsAndPropagatesPublishFailure() throws Exception {
        var sends = new AtomicInteger();
        assertFalse(CommandPublication.publish(clock, now, () -> true, sends::incrementAndGet));
        assertFalse(CommandPublication.publish(clock, now.plusSeconds(1), () -> false, sends::incrementAndGet));
        assertEquals(0, sends.get());
        assertThrows(java.io.IOException.class, () -> CommandPublication.publish(clock, now.plusSeconds(1),
                () -> true, () -> { throw new java.io.IOException("publish failed"); }));
        assertTrue(CommandPublication.publish(clock, now.plusSeconds(1), () -> true, sends::incrementAndGet));
        assertEquals(1, sends.get());
    }
}
