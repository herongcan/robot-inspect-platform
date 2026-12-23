package com.robot.inspect.device;

import java.time.Duration;
import java.time.Instant;

/** Only heartbeats enter this comparison. receivedAt is fixed before queue delivery. */
record HeartbeatWatermark(String messageId, long sequence, long eventMillis, Instant receivedAt) {
    boolean accepts(HeartbeatWatermark next) {
        return !messageId.equals(next.messageId) && next.sequence > sequence
                && next.eventMillis >= eventMillis && !next.receivedAt.isBefore(receivedAt);
    }

    boolean online(Instant now, Duration timeout) {
        return !now.isBefore(receivedAt) && now.isBefore(receivedAt.plus(timeout));
    }
}
