package com.robot.inspect.patrol.application;

import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

import static org.springframework.http.HttpStatus.CONFLICT;

public final class PatrolState {
    private static final Map<String, Set<String>> TASK = Map.of(
            "PENDING", Set.of("DISPATCHING", "CANCELLED"),
            "DISPATCHING", Set.of("PENDING", "DISPATCHED", "FAILED"),
            "DISPATCHED", Set.of("ACCEPTED", "FAILED", "CANCELLED"),
            "ACCEPTED", Set.of("RUNNING", "FAILED", "CANCELLED"),
            "RUNNING", Set.of("PAUSED", "COMPLETED", "CANCELLED"),
            "PAUSED", Set.of("RUNNING", "FAILED", "CANCELLED"));
    private static final Map<String, Set<String>> POINT = Map.of(
            "PENDING", Set.of("RUNNING"),
            "RUNNING", Set.of("COMPLETED", "FAILED"),
            "FAILED", Set.of("SKIPPED"));

    private PatrolState() {}

    public static void task(String source, String target) {
        if (!TASK.getOrDefault(source, Set.of()).contains(target)) {
            throw new ResponseStatusException(CONFLICT);
        }
    }

    public static void point(String source, String target, boolean skipAllowed) {
        if (!POINT.getOrDefault(source, Set.of()).contains(target)
                || ("SKIPPED".equals(target) && !skipAllowed)) {
            throw new ResponseStatusException(CONFLICT);
        }
    }
}
