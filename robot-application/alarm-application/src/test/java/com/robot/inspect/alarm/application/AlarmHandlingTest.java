package com.robot.inspect.alarm.application;

import com.robot.inspect.common.live.LiveEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class AlarmHandlingTest {
    private static final String ALARM = "alarm-1";
    private static final String ACTOR = "operator-1";
    private static final String TRACE = "trace-1";

    @Test
    void acknowledgeLocksAuditsAndPublishesHandlingEventInOrder() {
        var repository = new FakeRepository(new AlarmHandlingRepository.State("ACTIVE", "UNACKNOWLEDGED", "device-1"));
        var events = new ArrayList<Object>();
        var handling = new AlarmHandling(repository, event -> {
            repository.calls.add("publish");
            events.add(event);
        });

        handling.apply(ALARM, AlarmHandling.Action.ACKNOWLEDGE, ACTOR, TRACE, null);

        assertEquals(List.of("lock", "acknowledge", "audit", "publish"), repository.calls);
        assertEquals("operator-1", repository.actor);
        assertEquals("trace-1", repository.trace);
        assertEquals("ALARM_ACKNOWLEDGE", repository.actionCode);
        assertTrue(events.stream().anyMatch(value -> value instanceof LiveEvent event
                && "ALARM".equals(event.type())
                && "device-1".equals(event.deviceId())
                && "ACKNOWLEDGED".equals(event.data().get("handlingStatus"))));
    }

    @Test
    void resolveRequiresRecoveredConditionAndKeepsDescription() {
        var repository = new FakeRepository(new AlarmHandlingRepository.State("ACTIVE", "PROCESSING", "device-1"));
        var handling = new AlarmHandling(repository, event -> {});
        var conflict = assertThrows(AlarmHandlingException.class,
                () -> handling.apply(ALARM, AlarmHandling.Action.RESOLVE, ACTOR, TRACE, "done"));
        assertEquals(AlarmHandlingException.Kind.CONFLICT, conflict.kind());

        repository.state = new AlarmHandlingRepository.State("RECOVERED", "PROCESSING", "device-1");
        handling.apply(ALARM, AlarmHandling.Action.RESOLVE, ACTOR, TRACE, "done");
        assertEquals("done", repository.description);
    }

    @Test
    void invalidInputMissingAlarmAndIllegalTransitionUseApplicationKinds() {
        var repository = new FakeRepository(new AlarmHandlingRepository.State("ACTIVE", "UNACKNOWLEDGED", "device-1"));
        var handling = new AlarmHandling(repository, event -> {});
        var tooLong = "x".repeat(2049);
        assertEquals(AlarmHandlingException.Kind.BAD_REQUEST,
                assertThrows(AlarmHandlingException.class,
                        () -> handling.apply(ALARM, AlarmHandling.Action.ACKNOWLEDGE, ACTOR, TRACE, tooLong)).kind());
        assertTrue(repository.calls.isEmpty());

        repository.state = null;
        assertEquals(AlarmHandlingException.Kind.NOT_FOUND,
                assertThrows(AlarmHandlingException.class,
                        () -> handling.apply(ALARM, AlarmHandling.Action.ACKNOWLEDGE, ACTOR, TRACE, null)).kind());
    }

    private static final class FakeRepository implements AlarmHandlingRepository {
        private State state;
        private final List<String> calls = new ArrayList<>();
        private String actor;
        private String trace;
        private String actionCode;
        private String description;

        private FakeRepository(State state) {
            this.state = state;
        }

        @Override
        public Optional<State> lockAlarm(String alarmId) {
            calls.add("lock");
            return Optional.ofNullable(state);
        }

        @Override
        public void acknowledge(String alarmId, String actor) {
            calls.add("acknowledge");
            this.actor = actor;
            state = new State(state.conditionStatus(), "ACKNOWLEDGED", state.deviceId());
        }

        @Override
        public void startProcessing(String alarmId, String actor) {
            calls.add("startProcessing");
            this.actor = actor;
            state = new State(state.conditionStatus(), "PROCESSING", state.deviceId());
        }

        @Override
        public void resolve(String alarmId, String actor, String description) {
            calls.add("resolve");
            this.actor = actor;
            this.description = description;
            state = new State(state.conditionStatus(), "RESOLVED", state.deviceId());
        }

        @Override
        public void close(String alarmId, String actor) {
            calls.add("close");
            this.actor = actor;
            state = new State(state.conditionStatus(), "CLOSED", state.deviceId());
        }

        @Override
        public void appendSuccessAudit(String operationId, String actor, String alarmId, String actionCode, String traceId) {
            calls.add("audit");
            this.actor = actor;
            this.actionCode = actionCode;
            this.trace = traceId;
        }
    }
}
