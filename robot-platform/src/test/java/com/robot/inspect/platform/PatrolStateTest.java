package com.robot.inspect.platform;

import com.robot.inspect.patrol.application.PatrolState;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PatrolStateTest {
    @Test
    void checksEveryTaskTransition() {
        var valid = Map.of(
                "PENDING", Set.of("DISPATCHING", "CANCELLED"),
                "DISPATCHING", Set.of("PENDING", "DISPATCHED", "FAILED"),
                "DISPATCHED", Set.of("ACCEPTED", "FAILED", "CANCELLED"),
                "ACCEPTED", Set.of("RUNNING", "FAILED", "CANCELLED"),
                "RUNNING", Set.of("PAUSED", "COMPLETED", "CANCELLED"),
                "PAUSED", Set.of("RUNNING", "FAILED", "CANCELLED"));
        var states = Set.of("PENDING", "DISPATCHING", "DISPATCHED", "ACCEPTED", "RUNNING", "PAUSED",
                "COMPLETED", "FAILED", "CANCELLED");
        for (String from : states) {
            for (String to : states) {
                if (valid.getOrDefault(from, Set.of()).contains(to)) {
                    assertDoesNotThrow(() -> PatrolState.task(from, to));
                } else {
                    assertThrows(ResponseStatusException.class, () -> PatrolState.task(from, to));
                }
            }
        }
    }

    @Test
    void rejectsUnapprovedSkippedPointAndSkippingAnyPointWithoutFailure() {
        var states = Set.of("PENDING", "RUNNING", "COMPLETED", "FAILED", "SKIPPED");
        var valid = Map.of("PENDING", Set.of("RUNNING"), "RUNNING", Set.of("COMPLETED", "FAILED"),
                "FAILED", Set.of("SKIPPED"));
        for (String from : states) {
            for (String to : states) {
                if (valid.getOrDefault(from, Set.of()).contains(to)) {
                    assertDoesNotThrow(() -> PatrolState.point(from, to, true));
                } else {
                    assertThrows(ResponseStatusException.class, () -> PatrolState.point(from, to, true));
                }
            }
        }
        assertThrows(ResponseStatusException.class, () -> PatrolState.point("FAILED", "SKIPPED", false));
    }
}
