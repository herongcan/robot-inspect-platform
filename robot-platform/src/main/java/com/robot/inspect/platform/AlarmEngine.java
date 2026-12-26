package com.robot.inspect.platform;

import com.robot.inspect.common.mq.Uplink;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

@Service
class AlarmEngine {
    enum Operator {
        GT, GTE, LT, LTE, EQ, NE;
        boolean matches(int delta) {
            return switch (this) {
                case GT -> delta > 0;
                case GTE -> delta >= 0;
                case LT -> delta < 0;
                case LTE -> delta <= 0;
                case EQ -> delta == 0;
                case NE -> delta != 0;
            };
        }

        boolean validRecovery(BigDecimal threshold, BigDecimal recovery) {
            if (recovery == null) return true;
            return switch (this) {
                case GT, GTE -> recovery.compareTo(threshold) <= 0;
                case LT, LTE -> recovery.compareTo(threshold) >= 0;
                case EQ, NE -> false;
            };
        }
    }

    private record Rule(String id, Operator operator, BigDecimal threshold, BigDecimal recovery,
                        int seconds, String level, int version) {}
    private record State(int generation, int version, long sequence, long event, Long since) {}
    private final JdbcTemplate jdbc;

    AlarmEngine(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void accept(Uplink message) {
        if (!"TELEMETRY".equals(message.messageType()) || message.sequence() <= 0 || message.timestamp() <= 0) return;
        var types = jdbc.queryForList("""
                SELECT device_type FROM robot_device
                WHERE device_id=? AND enabled AND credential_status='ACTIVE' AND credential_version=?
                FOR UPDATE
                """, String.class, message.deviceId(), message.credentialVersion());
        if (types.isEmpty()) return;
        var metrics = new LinkedHashMap<String, Object>();
        for (String field : java.util.List.of("batteryLevel","x","y","theta")) {
            if (message.payload().containsKey(field)) metrics.put(field,message.payload().get(field));
        }
        if (message.payload().get("metric") instanceof String metric && !metrics.containsKey(metric)) {
            metrics.put(metric,message.payload().get("value"));
        }
        for (var entry : metrics.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList()) {
            if (!(entry.getValue() instanceof Number value) || !Double.isFinite(value.doubleValue())) continue;
            var decimal = new BigDecimal(value.toString());
            if (decimal.precision()-decimal.scale()>16 || decimal.stripTrailingZeros().scale()>8) continue;
            var rules = jdbc.query("""
                    SELECT rule_id,operator,threshold,recovery_threshold,duration_seconds,alarm_level,version
                    FROM alarm_rule WHERE enabled AND metric=? AND (device_id IS NULL OR device_id=?)
                      AND (device_type IS NULL OR device_type=?) ORDER BY rule_id FOR UPDATE
                    """, (row,index) -> new Rule(row.getString(1),Operator.valueOf(row.getString(2)),
                    row.getBigDecimal(3),row.getBigDecimal(4),row.getInt(5),row.getString(6),row.getInt(7)),
                    entry.getKey(),message.deviceId(),types.getFirst());
            for (var rule : rules) apply(rule,message,entry.getKey(),decimal);
        }
    }

    private void apply(Rule rule, Uplink event, String metric, BigDecimal value) {
        String device = event.deviceId();
        jdbc.update("""
                INSERT INTO alarm_rule_state(rule_id,device_id) VALUES(?,?)
                ON DUPLICATE KEY UPDATE id=id
                """,rule.id(),device);
        State old = jdbc.queryForObject("""
                SELECT generation,rule_version,sequence,event_ms,since_ms
                FROM alarm_rule_state WHERE rule_id=? AND device_id=? FOR UPDATE
                """,(row,index) -> new State(row.getInt(1),row.getInt(2),row.getLong(3),row.getLong(4),
                row.getObject(5,Long.class)),rule.id(),device);
        boolean sameGeneration = old.generation()==event.credentialVersion();
        if (old.generation()>event.credentialVersion() || (sameGeneration
                && (event.sequence()<=old.sequence() || event.timestamp()<old.event()))) return;
        Long since = sameGeneration && old.version()==rule.version() ? old.since() : null;
        String key = device+":"+rule.id()+":"+metric;
        boolean active = !jdbc.queryForList("SELECT id FROM alarm_record WHERE active_key=? FOR UPDATE",key).isEmpty();
        Timestamp timestamp = Timestamp.from(Instant.ofEpochMilli(event.timestamp()));
        if (active) {
            BigDecimal recovery = rule.recovery()==null ? rule.threshold() : rule.recovery();
            if (!rule.operator().matches(value.compareTo(recovery))) {
                jdbc.update("""
                        UPDATE alarm_record SET condition_status='RECOVERED', recovered_at=?,
                            version=version+1 WHERE active_key=? AND condition_status='ACTIVE'
                        """,timestamp,key);
            }
            since=null;
        } else if (!rule.operator().matches(value.compareTo(rule.threshold()))) {
            since=null;
        } else {
            if (since==null) since=event.timestamp();
            if (event.timestamp()-since >= rule.seconds()*1000L) {
                jdbc.update("""
                        INSERT INTO alarm_record(alarm_id,alarm_instance_id,device_id,rule_id,metric,trigger_value,
                            condition_status,handling_status,alarm_level,triggered_at)
                        VALUES(?,?,?,?,?,?,'ACTIVE','UNACKNOWLEDGED',?,?)
                        """, UUID.randomUUID().toString(), UUID.randomUUID().toString(), device, rule.id(), metric,
                        value,rule.level(),timestamp);
                since=null;
            }
        }
        jdbc.update("""
                UPDATE alarm_rule_state SET generation=?,rule_version=?,sequence=?,event_ms=?,since_ms=?
                WHERE rule_id=? AND device_id=?
                """,event.credentialVersion(),rule.version(),event.sequence(),event.timestamp(),since,rule.id(),device);
    }
}
