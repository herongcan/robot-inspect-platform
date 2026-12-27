package com.robot.inspect.platform;

import com.robot.inspect.patrol.application.PatrolTasks;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

final class PatrolTransitionScenario {
    public static void main(String[] args) {
        var application = new SpringApplication(PlatformApplication.class);
        try (var context = application.run("--server.address=127.0.0.1", "--server.port=0")) {
            var tasks = context.getBean(PatrolTasks.class);
            var jdbc = context.getBean(JdbcTemplate.class);
            String id = args[0];
            String first = args[1];
            String second = args[2];
            tasks.applyConfirmedTransition(id, 0, "DISPATCHING");
            reject(() -> tasks.applyConfirmedTransition(id, 0, "DISPATCHED"));
            reject(() -> tasks.applyConfirmedTransition(id, 1, "ACCEPTED"));
            tasks.applyConfirmedTransition(id, 1, "DISPATCHED");
            tasks.applyConfirmedTransition(id, 2, "ACCEPTED");
            tasks.applyConfirmedTransition(id, 3, "RUNNING");
            reject(() -> tasks.applyConfirmedTransition(id, 4, "COMPLETED"));
            tasks.applyConfirmedTransition(id, 4, "PAUSED");
            reject(() -> tasks.applyPointTransition(id, 5, first, "RUNNING"));
            tasks.applyConfirmedTransition(id, 5, "RUNNING");
            tasks.applyPointTransition(id, 6, first, "RUNNING");
            tasks.applyPointTransition(id, 7, first, "FAILED");
            reject(() -> tasks.applyPointTransition(id, 8, first, "SKIPPED"));
            jdbc.update("UPDATE patrol_task SET allow_failed_point_skip=TRUE WHERE task_id=?", id);
            tasks.applyPointTransition(id, 8, first, "SKIPPED");
            tasks.applyPointTransition(id, 9, second, "RUNNING");
            tasks.applyPointTransition(id, 10, second, "COMPLETED");
            if (!"COMPLETED".equals(tasks.applyConfirmedTransition(id, 11, "COMPLETED").taskStatus())) {
                throw new AssertionError("Task was not completed");
            }
        }
    }

    private static void reject(Runnable transition) {
        try {
            transition.run();
            throw new AssertionError("Invalid transition succeeded");
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() != 409) {
                throw failure;
            }
        }
    }
}
