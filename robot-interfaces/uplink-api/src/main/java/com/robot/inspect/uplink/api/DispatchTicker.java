package com.robot.inspect.uplink.api;

import com.robot.inspect.command.application.DispatchCoordinator;
import com.robot.inspect.patrol.application.TaskDispatch;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = {"robot.ingress.enabled", "robot.command.enabled", "robot.dispatch.enabled"}, havingValue = "true")
public class DispatchTicker {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(DispatchTicker.class);
    private final TaskDispatch dispatch;
    private final DispatchCoordinator coordinator;

    public DispatchTicker(TaskDispatch dispatch, DispatchCoordinator coordinator) {
        this.dispatch = dispatch;
        this.coordinator = coordinator;
    }

    @Scheduled(fixedDelayString = "${robot.dispatch.poll-ms:500}")
    public void assign() {
        for (String id : dispatch.pending()) {
            boolean acquired = false;
            try {
                acquired = coordinator.lock(id);
                if (!acquired) continue;
                dispatch.assign(id, null);
            } catch (RuntimeException failure) {
                LOG.warn("Dispatch deferred taskId={} reason={}", id, failure.getClass().getSimpleName());
            } finally {
                if (acquired) coordinator.unlock(id);
            }
        }
    }
}
