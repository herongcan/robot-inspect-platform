package com.robot.inspect.alarm.application;

import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.mq.Uplink;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.robot.inspect.alarm.application.AlarmEngine.Operator.GTE;
import static org.junit.jupiter.api.Assertions.*;

class AlarmEngineTest {
    private static final String DEVICE = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final long START = 1000L;

    @Test
    void thresholdOperatorsKeepExactBoundarySemantics() {
        assertTrue(GTE.matches(0));
        assertFalse(AlarmEngine.Operator.GT.matches(0));
        assertTrue(GTE.validRecovery(BigDecimal.valueOf(50), BigDecimal.valueOf(45)));
        assertFalse(AlarmEngine.Operator.LTE.validRecovery(BigDecimal.valueOf(50), BigDecimal.valueOf(45)));
    }

    @Test
    void publishesActiveAlarmOnlyAfterDurationAndPersistsState() {
        var repository = new FakeRepository();
        repository.deviceType = "WHEEL";
        repository.rules = List.of(new AlarmEvaluationRepository.RuleRow(
                "rule-1", "GTE", BigDecimal.valueOf(50), BigDecimal.valueOf(45), 3, "WARN", 1));
        var events = new ArrayList<Object>();
        var engine = new AlarmEngine(repository, event -> events.add(event));

        engine.accept(telemetry(1, START, 50));
        assertTrue(repository.inserts.isEmpty());
        engine.accept(telemetry(2, START + 3000, 51));

        assertEquals(1, repository.inserts.size());
        var inserted = repository.inserts.getFirst();
        assertEquals(DEVICE, inserted.deviceId());
        assertEquals("rule-1", inserted.ruleId());
        assertEquals("temperature", inserted.metric());
        assertEquals(RuleValues.triggerValue(51), inserted.triggerValue());
        assertEquals("WARN", inserted.alarmLevel());
        assertNull(repository.state.sinceMillis());
        assertEquals(2, repository.state.sequence());
        assertTrue(events.stream().anyMatch(value -> {
            if (!(value instanceof LiveEvent event)) return false;
            return "ALARM".equals(event.type())
                    && DEVICE.equals(event.deviceId())
                    && inserted.alarmId().equals(event.data().get("alarmId"))
                    && "ACTIVE".equals(event.data().get("conditionStatus"));
        }));
    }

    @Test
    void recoveryPublishesEventAndKeepsHandlingStateOutOfEngine() {
        var repository = new FakeRepository();
        repository.deviceType = "WHEEL";
        repository.rules = List.of(new AlarmEvaluationRepository.RuleRow(
                "rule-1", "GTE", BigDecimal.valueOf(50), BigDecimal.valueOf(45), 0, "WARN", 1));
        repository.activeAlarmId = Optional.of("alarm-1");
        var events = new ArrayList<Object>();
        var engine = new AlarmEngine(repository, event -> events.add(event));

        engine.accept(telemetry(2, START + 1000, 44));

        assertEquals("rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa:rule-1:temperature", repository.recoveredKey);
        assertTrue(events.stream().anyMatch(value -> value instanceof LiveEvent event
                && "ALARM".equals(event.type())
                && "alarm-1".equals(event.data().get("alarmId"))
                && "RECOVERED".equals(event.data().get("conditionStatus"))));
    }

    @Test
    void lateOrDuplicateSequenceDoesNotMutateStateOrPublish() {
        var repository = new FakeRepository();
        repository.deviceType = "WHEEL";
        repository.rules = List.of(new AlarmEvaluationRepository.RuleRow(
                "rule-1", "GTE", BigDecimal.valueOf(50), BigDecimal.valueOf(45), 0, "WARN", 1));
        repository.state = new AlarmEvaluationRepository.StateRow(2, 1, 10, 5000L, null);
        repository.hasState = true;
        var events = new ArrayList<Object>();
        var engine = new AlarmEngine(repository, event -> events.add(event));

        engine.accept(telemetry(9, 6000, 51));

        assertEquals(1, repository.locksAfterDevice);
        assertNull(repository.lastUpdatedState);
        assertTrue(repository.inserts.isEmpty());
        assertTrue(events.isEmpty());
    }

    private static Uplink telemetry(long sequence, long timestamp, int value) {
        return new Uplink("message-" + sequence, DEVICE, "TELEMETRY", timestamp, sequence, "trace", "1.0",
                Map.of("metric", "temperature", "value", value), "MQTT_VENDOR_A", 1, timestamp);
    }

    private static final class RuleValues {
        private static BigDecimal triggerValue(int value) {
            return new BigDecimal(Integer.toString(value));
        }
    }

    private static final class FakeRepository implements AlarmEvaluationRepository {
        private String deviceType;
        private List<RuleRow> rules = List.of();
        private StateRow state = new StateRow(1, 1, 0, 0L, null);
        private boolean hasState;
        private Optional<String> activeAlarmId = Optional.empty();
        private final List<AlarmInsert> inserts = new ArrayList<>();
        private int locksAfterDevice;
        private StateUpdate lastUpdatedState;
        private String recoveredKey;

        @Override
        public Optional<String> lockDeviceType(String deviceId, int credentialVersion) {
            return Optional.ofNullable(deviceType);
        }

        @Override
        public List<RuleRow> lockRules(String metric, String deviceId, String deviceType) {
            return rules;
        }

        @Override
        public void ensureState(String ruleId, String deviceId) {
            hasState = true;
        }

        @Override
        public StateRow lockState(String ruleId, String deviceId) {
            locksAfterDevice++;
            if (!hasState) throw new AssertionError("state must be ensured before locking");
            return state;
        }

        @Override
        public Optional<String> lockActiveAlarmId(String activeKey) {
            return activeAlarmId;
        }

        @Override
        public void markRecovered(String activeKey, java.time.Instant recoveredAt) {
            recoveredKey = activeKey;
        }

        @Override
        public void insert(AlarmInsert alarm) {
            inserts.add(alarm);
        }

        @Override
        public void updateState(StateUpdate state) {
            lastUpdatedState = state;
            this.state = new StateRow(state.generation(), state.ruleVersion(), state.sequence(), state.eventMillis(), state.sinceMillis());
        }
    }
}
