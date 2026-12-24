package com.robot.inspect.gateway;

import java.time.Clock;
import java.time.Instant;
import java.util.function.BooleanSupplier;

final class CommandPublication {
    @FunctionalInterface
    interface Send {
        void publish() throws Exception;
    }

    private CommandPublication() {}

    static boolean publish(Clock clock, Instant expiresAt, BooleanSupplier eligible, Send send) throws Exception {
        if (!clock.instant().isBefore(expiresAt) || !eligible.getAsBoolean()
                || !clock.instant().isBefore(expiresAt)) {
            return false;
        }
        send.publish();
        return true;
    }
}
