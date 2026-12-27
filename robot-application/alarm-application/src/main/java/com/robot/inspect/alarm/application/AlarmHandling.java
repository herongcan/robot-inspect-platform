package com.robot.inspect.alarm.application;

import com.robot.inspect.common.live.LiveEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static com.robot.inspect.alarm.application.AlarmHandlingException.Kind.BAD_REQUEST;
import static com.robot.inspect.alarm.application.AlarmHandlingException.Kind.CONFLICT;
import static com.robot.inspect.alarm.application.AlarmHandlingException.Kind.NOT_FOUND;

public class AlarmHandling {
    public enum Action {
        ACKNOWLEDGE("UNACKNOWLEDGED", "ACKNOWLEDGED"),
        START_PROCESSING("ACKNOWLEDGED", "PROCESSING"),
        RESOLVE("PROCESSING", "RESOLVED"),
        CLOSE("RESOLVED", "CLOSED");

        private final String before;
        private final String after;

        Action(String before, String after) {
            this.before = before;
            this.after = after;
        }
    }

    private final AlarmHandlingRepository repository;
    private final ApplicationEventPublisher events;

    public AlarmHandling(AlarmHandlingRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    @Transactional
    public void apply(String id, Action action, String actor, String trace, String description) {
        if (description != null && description.length() > 2048) {
            throw new AlarmHandlingException(BAD_REQUEST);
        }
        var state = repository.lockAlarm(id).orElseThrow(() -> new AlarmHandlingException(NOT_FOUND));
        if (!action.before.equals(state.handlingStatus())
                || (action == Action.RESOLVE && !"RECOVERED".equals(state.conditionStatus()))) {
            throw new AlarmHandlingException(CONFLICT);
        }
        switch (action) {
            case ACKNOWLEDGE -> repository.acknowledge(id, actor);
            case START_PROCESSING -> repository.startProcessing(id, actor);
            case RESOLVE -> repository.resolve(id, actor, description);
            case CLOSE -> repository.close(id, actor);
        }
        repository.appendSuccessAudit(UUID.randomUUID().toString(), actor, id, "ALARM_" + action.name(), trace);
        events.publishEvent(LiveEvent.alarm(state.deviceId(), id, "handlingStatus", action.after));
    }
}
