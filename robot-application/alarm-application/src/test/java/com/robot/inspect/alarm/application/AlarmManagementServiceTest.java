package com.robot.inspect.alarm.application;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class AlarmManagementServiceTest {
    @Test
    void createValidatesAndReturnsProjectedRule() {
        var repository = new FakeRepository();
        var service = new AlarmManagementService(repository);
        var command = command("GTE", "50", "45", true, null);

        var created = service.create(command);

        assertEquals(repository.inserted.ruleId(), created.get("ruleId"));
        assertEquals("Thermal", created.get("ruleName"));
        assertEquals("GTE", created.get("operator"));
        assertEquals(true, repository.inserted.enabled());
        assertNotNull(repository.inserted.ruleId());
        assertFalse(created.containsKey("id"));
        assertFalse(created.containsKey("activeKey"));

        var invalid = command("GTE", "50", "55", true, null);
        var failure = assertThrows(AlarmRuleException.class, () -> service.create(invalid));
        assertEquals(AlarmRuleException.Kind.BAD_REQUEST, failure.kind());
    }

    @Test
    void editRequiresVersionAndTreatsZeroRowsAsConflict() {
        var repository = new FakeRepository();
        var service = new AlarmManagementService(repository);

        var missingVersion = command("GTE", "50", "45", true, null);
        assertEquals(AlarmRuleException.Kind.BAD_REQUEST,
                assertThrows(AlarmRuleException.class, () -> service.edit("rule-1", missingVersion)).kind());

        repository.updateRows = 0;
        var conflict = assertThrows(AlarmRuleException.class,
                () -> service.edit("rule-1", command("GTE", "51", "46", true, 0)));
        assertEquals(AlarmRuleException.Kind.CONFLICT, conflict.kind());

        repository.updateRows = 1;
        assertEquals("Thermal", service.edit("rule-1", command("GTE", "51", "46", true, 0)).get("ruleName"));
    }

    @Test
    void listsWithPaginationAndMapsMissingAlarmToNotFound() {
        var repository = new FakeRepository();
        var service = new AlarmManagementService(repository);

        var page = service.rules(null, null);
        assertEquals(1, page.total());
        assertEquals("Thermal", page.records().getFirst().get("ruleName"));
        assertEquals(20, repository.lastLimit);
        assertEquals(0, repository.lastOffset);

        var invalidPage = assertThrows(AlarmRuleException.class, () -> service.rules(0, 20));
        assertEquals(AlarmRuleException.Kind.BAD_REQUEST, invalidPage.kind());

        assertEquals(0, service.activeAlarmCount());
        var active = FakeRepository.row("alarm_record", "alarm_id", "alarm-1");
        active.put("condition_status", "ACTIVE");
        repository.alarm = Optional.of(active);
        assertEquals(1, service.activeAlarmCount());
        repository.alarm = Optional.empty();
        var missing = assertThrows(AlarmRuleException.class, () -> service.alarm("missing"));
        assertEquals(AlarmRuleException.Kind.NOT_FOUND, missing.kind());
    }

    private static AlarmManagementService.Command command(String operator, String threshold, String recovery,
                                                            boolean enabled, Integer version) {
        return new AlarmManagementService.Command("Thermal", null, null, "temperature",
                AlarmEngine.Operator.valueOf(operator), new BigDecimal(threshold), new BigDecimal(recovery),
                3, "WARN", enabled, version);
    }

    private static final class FakeRepository implements AlarmRuleRepository {
        private Draft inserted;
        private int updateRows = 1;
        private Optional<Map<String, Object>> alarm = Optional.of(row("alarm_record", "alarm_id", "alarm-1"));
        private int lastLimit;
        private long lastOffset;

        @Override
        public void insert(Draft draft) {
            inserted = draft;
        }

        @Override
        public int update(String ruleId, Draft draft, int version) {
            inserted = draft;
            return updateRows;
        }

        @Override
        public Optional<Map<String, Object>> findRule(String ruleId) {
            return Optional.of(row("alarm_rule", "rule_id", ruleId));
        }

        @Override
        public long countRules() {
            return 1;
        }

        @Override
        public List<Map<String, Object>> listRules(int limit, long offset) {
            lastLimit = limit;
            lastOffset = offset;
            return List.of(row("alarm_rule", "rule_id", "rule-1"));
        }

        @Override
        public Optional<Map<String, Object>> findAlarm(String alarmId) {
            return alarm;
        }

        @Override
        public long countActiveAlarms() {
            return alarm.filter(value -> "ACTIVE".equals(value.get("condition_status"))).isPresent() ? 1 : 0;
        }

        @Override
        public long countAlarms() {
            return alarm.isPresent() ? 1 : 0;
        }

        @Override
        public List<Map<String, Object>> listAlarms(int limit, long offset) {
            return alarm.map(List::of).orElse(List.of());
        }

        private static Map<String, Object> row(String table, String idColumn, String id) {
            var row = new LinkedHashMap<String, Object>();
            row.put("id", 1);
            row.put("active_key", "hidden");
            row.put(idColumn, id);
            row.put("rule_name", "Thermal");
            row.put("operator", "GTE");
            return row;
        }
    }
}
