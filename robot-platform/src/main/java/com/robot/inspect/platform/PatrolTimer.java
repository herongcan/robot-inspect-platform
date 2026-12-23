package com.robot.inspect.platform;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
class PatrolTimer {
    private static final Logger LOG = LoggerFactory.getLogger(PatrolTimer.class);
    private final PatrolTasks tasks;

    PatrolTimer(PatrolTasks tasks) {
        this.tasks = tasks;
    }

    @Scheduled(fixedDelayString = "${robot.patrol.poll-ms:1000}")
    void fireDuePlans() {
        for (String id : tasks.due()) {
            try {
                tasks.fire(id);
            } catch (RuntimeException failure) {
                LOG.warn("Patrol plan not generated planId={} reason={}", id, failure.getClass().getSimpleName());
            }
        }
    }
}
