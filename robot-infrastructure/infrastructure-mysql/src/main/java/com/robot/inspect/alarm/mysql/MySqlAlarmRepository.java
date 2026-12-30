package com.robot.inspect.alarm.mysql;

import com.robot.inspect.alarm.application.AlarmEvaluationRepository;
import com.robot.inspect.alarm.application.AlarmHandlingRepository;
import com.robot.inspect.alarm.application.AlarmRuleRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class MySqlAlarmRepository implements AlarmEvaluationRepository, AlarmHandlingRepository, AlarmRuleRepository {
    private final JdbcTemplate jdbc;

    public MySqlAlarmRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<String> lockDeviceType(String deviceId, int credentialVersion) {
        return jdbc.queryForList("""
                SELECT device_type FROM robot_device
                WHERE device_id=? AND enabled AND credential_status='ACTIVE' AND credential_version=?
                FOR UPDATE
                """, String.class, deviceId, credentialVersion).stream().findFirst();
    }

    @Override
    public List<RuleRow> lockRules(String metric, String deviceId, String deviceType) {
        return jdbc.query("""
                SELECT rule_id,operator,threshold,recovery_threshold,duration_seconds,alarm_level,version
                FROM alarm_rule WHERE enabled AND metric=? AND (device_id IS NULL OR device_id=?)
                  AND (device_type IS NULL OR device_type=?) ORDER BY rule_id FOR UPDATE
                """, (row, index) -> new RuleRow(row.getString(1), row.getString(2), row.getBigDecimal(3),
                row.getBigDecimal(4), row.getInt(5), row.getString(6), row.getInt(7)),
                metric, deviceId, deviceType);
    }

    @Override
    public void ensureState(String ruleId, String deviceId) {
        jdbc.update("""
                INSERT INTO alarm_rule_state(rule_id,device_id) VALUES(?,?)
                ON DUPLICATE KEY UPDATE id=id
                """, ruleId, deviceId);
    }

    @Override
    public StateRow lockState(String ruleId, String deviceId) {
        return jdbc.queryForObject("""
                SELECT generation,rule_version,sequence,event_ms,since_ms
                FROM alarm_rule_state WHERE rule_id=? AND device_id=? FOR UPDATE
                """, (row, index) -> new StateRow(row.getInt(1), row.getInt(2), row.getLong(3), row.getLong(4),
                row.getObject(5, Long.class)), ruleId, deviceId);
    }

    @Override
    public Optional<String> lockActiveAlarmId(String activeKey) {
        return jdbc.queryForList("SELECT alarm_id FROM alarm_record WHERE active_key=? FOR UPDATE",
                String.class, activeKey).stream().findFirst();
    }

    @Override
    public void markRecovered(String activeKey, Instant recoveredAt) {
        jdbc.update("""
                UPDATE alarm_record SET condition_status='RECOVERED', recovered_at=?,
                    version=version+1 WHERE active_key=? AND condition_status='ACTIVE'
                """, Timestamp.from(recoveredAt), activeKey);
    }

    @Override
    public void insert(AlarmInsert alarm) {
        jdbc.update("""
                INSERT INTO alarm_record(alarm_id,alarm_instance_id,device_id,rule_id,metric,trigger_value,
                    condition_status,handling_status,alarm_level,triggered_at)
                VALUES(?,?,?,?,?,?,'ACTIVE','UNACKNOWLEDGED',?,?)
                """, alarm.alarmId(), alarm.instanceId(), alarm.deviceId(), alarm.ruleId(), alarm.metric(),
                alarm.triggerValue(), alarm.alarmLevel(), Timestamp.from(alarm.triggeredAt()));
    }

    @Override
    public void updateState(StateUpdate state) {
        jdbc.update("""
                UPDATE alarm_rule_state SET generation=?,rule_version=?,sequence=?,event_ms=?,since_ms=?
                WHERE rule_id=? AND device_id=?
                """, state.generation(), state.ruleVersion(), state.sequence(), state.eventMillis(),
                state.sinceMillis(), state.ruleId(), state.deviceId());
    }

    @Override
    public Optional<State> lockAlarm(String alarmId) {
        return jdbc.query("""
                SELECT condition_status,handling_status,device_id FROM alarm_record WHERE alarm_id=? FOR UPDATE
                """, (row, index) -> new State(row.getString(1), row.getString(2), row.getString(3)),
                alarmId).stream().findFirst();
    }

    @Override
    public void acknowledge(String alarmId, String actor) {
        jdbc.update("""
                UPDATE alarm_record SET handling_status=?, acknowledged_by=?,
                    acknowledged_at=UTC_TIMESTAMP(3), version=version+1 WHERE alarm_id=?
                """, "ACKNOWLEDGED", actor, alarmId);
    }

    @Override
    public void startProcessing(String alarmId, String actor) {
        jdbc.update("""
                UPDATE alarm_record SET handling_status=?, processing_by=?,
                    processing_at=UTC_TIMESTAMP(3), version=version+1 WHERE alarm_id=?
                """, "PROCESSING", actor, alarmId);
    }

    @Override
    public void resolve(String alarmId, String actor, String description) {
        jdbc.update("""
                UPDATE alarm_record SET handling_status=?, resolved_by=?,
                    resolved_at=UTC_TIMESTAMP(3), version=version+1, resolution_description=?
                WHERE alarm_id=?
                """, "RESOLVED", actor, description, alarmId);
    }

    @Override
    public void close(String alarmId, String actor) {
        jdbc.update("""
                UPDATE alarm_record SET handling_status=?, closed_by=?,
                    closed_at=UTC_TIMESTAMP(3), version=version+1 WHERE alarm_id=?
                """, "CLOSED", actor, alarmId);
    }

    @Override
    public void appendSuccessAudit(String operationId, String actor, String alarmId, String actionCode, String traceId) {
        jdbc.update("""
                INSERT INTO sys_audit_log(operation_id,stage,attempt,actor_id,target_type,target_id,
                    action_code,outcome,reason_code,trace_id,occurred_at)
                VALUES(?,'RESULT',1,?,'ALARM',?,?,'SUCCESS','NONE',?,UTC_TIMESTAMP(3))
                """, operationId, actor, alarmId, actionCode, traceId);
    }

    @Override
    public void insert(Draft draft) {
        jdbc.update("""
                INSERT INTO alarm_rule(rule_id,rule_name,device_type,device_id,metric,operator,threshold,
                recovery_threshold,duration_seconds,alarm_level,enabled)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, draft.ruleId(), draft.ruleName(), draft.deviceType(), draft.deviceId(), draft.metric(),
                draft.operator(), draft.threshold(), draft.recoveryThreshold(), draft.durationSeconds(),
                draft.alarmLevel(), draft.enabled());
    }

    @Override
    public int update(String ruleId, Draft draft, int version) {
        return jdbc.update("""
                UPDATE alarm_rule SET rule_name=?,operator=?,threshold=?,recovery_threshold=?,duration_seconds=?,
                    alarm_level=?,enabled=?,version=version+1
                WHERE rule_id=? AND version=? AND metric=?
                    AND device_type <=> ? AND device_id <=> ?
                """, draft.ruleName(), draft.operator(), draft.threshold(), draft.recoveryThreshold(),
                draft.durationSeconds(), draft.alarmLevel(), draft.enabled(), ruleId, version, draft.metric(),
                draft.deviceType(), draft.deviceId());
    }

    @Override
    public Optional<Map<String, Object>> findRule(String ruleId) {
        return jdbc.queryForList("SELECT * FROM alarm_rule WHERE rule_id=?", ruleId).stream().findFirst();
    }

    @Override
    public long countRules() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM alarm_rule", Long.class);
    }

    @Override
    public List<Map<String, Object>> listRules(int limit, long offset) {
        return jdbc.queryForList("SELECT * FROM alarm_rule ORDER BY id DESC LIMIT ? OFFSET ?", limit, offset);
    }

    @Override
    public Optional<Map<String, Object>> findAlarm(String alarmId) {
        return jdbc.queryForList("SELECT * FROM alarm_record WHERE alarm_id=?", alarmId).stream().findFirst();
    }

    @Override
    public long countActiveAlarms() {
        Long value = jdbc.queryForObject(
                "SELECT COUNT(*) FROM alarm_record WHERE condition_status='ACTIVE'", Long.class);
        return value == null ? 0 : value;
    }

    @Override
    public long countAlarms() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM alarm_record", Long.class);
    }

    @Override
    public List<Map<String, Object>> listAlarms(int limit, long offset) {
        return jdbc.queryForList("SELECT * FROM alarm_record ORDER BY id DESC LIMIT ? OFFSET ?", limit, offset);
    }
}
