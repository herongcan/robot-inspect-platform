package com.robot.inspect.command.mysql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.command.application.CommandOutcomeRepository;
import com.robot.inspect.command.application.CommandRepository;
import com.robot.inspect.common.mq.CommandFeedback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public class MySqlCommandRepository implements CommandRepository, CommandOutcomeRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public MySqlCommandRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final String SELECT = """
            SELECT command.command_id,command.device_id,command.task_id,command.command_type,command.payload,
                command.command_status,outbox.expires_at,command.retry_count,command.version
            FROM device_command command LEFT JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
            """;

    @Override
    public boolean lockActor(String actor) {
        return !jdbc.queryForList("SELECT id FROM sys_user WHERE user_id=? FOR UPDATE", actor).isEmpty();
    }

    @Override
    public Optional<StoredCommand> findByActorAndKey(String actor, String key) {
        return jdbc.query(SELECT + " WHERE outbox.actor_id=? AND outbox.request_key=?", this::map, actor, key)
                .stream().findFirst();
    }

    @Override
    public Optional<String> lockTaskDevice(String taskId) {
        return jdbc.query("SELECT device_id FROM patrol_task WHERE task_id=? FOR UPDATE",
                (row, index) -> row.getString(1), taskId).stream().findFirst();
    }

    @Override
    public Optional<Boolean> lockDeviceActive(String deviceId) {
        return jdbc.query("""
                SELECT enabled AND credential_status='ACTIVE' AND pending_operation_id IS NULL
                FROM robot_device WHERE device_id=? FOR UPDATE
                """, (row, index) -> row.getBoolean(1), deviceId).stream().findFirst();
    }

    @Override
    public void insertCommand(String commandId, String deviceId, String taskId, String commandType, String payloadJson) {
        jdbc.update("""
                INSERT INTO device_command(command_id,device_id,task_id,command_type,payload,command_status)
                VALUES (?,?,?,?,?,'CREATED')
                """, commandId, deviceId, taskId, commandType, payloadJson);
    }

    @Override
    public void insertOutbox(String commandId, String actor, String key, Instant expiresAt, Instant availableAt) {
        jdbc.update("""
                INSERT INTO device_command_outbox(command_id,actor_id,request_key,expires_at,available_at)
                VALUES (?,?,?,?,?)
                """, commandId, actor, key, Timestamp.from(expiresAt), Timestamp.from(availableAt));
    }

    @Override
    public void expireAndTimeout(Instant now, int maxRetries) {
        Timestamp timestamp = Timestamp.from(now);
        jdbc.update("""
                UPDATE device_command command
                JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                SET command.command_status='TIMEOUT', command.completed_at=?, command.version=command.version+1
                WHERE (outbox.expires_at<=? AND command.command_status IN ('CREATED','SENDING','SENT'))
                   OR (command.command_status IN ('SENDING','SENT') AND command.retry_count>=?
                       AND (outbox.lease_until IS NULL OR outbox.lease_until<=?))
                """, timestamp, timestamp, maxRetries, timestamp);
    }

    @Override
    public List<String> lockDueCommandIds(Instant now, int maxRetries) {
        Timestamp timestamp = Timestamp.from(now);
        return jdbc.queryForList("""
                SELECT command.command_id
                FROM device_command_outbox outbox
                JOIN device_command command ON command.command_id=outbox.command_id
                WHERE outbox.available_at<=? AND outbox.expires_at>?
                  AND (command.command_status='CREATED' OR (
                      command.command_status IN ('SENDING','SENT') AND command.retry_count<?
                      AND (outbox.lease_until IS NULL OR outbox.lease_until<=?)))
                ORDER BY outbox.available_at, outbox.id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, String.class, timestamp, timestamp, maxRetries, timestamp);
    }

    @Override
    public void markSending(String commandId, Instant now, Instant leaseUntil) {
        jdbc.update("""
                UPDATE device_command SET retry_count=retry_count+IF(command_status IN ('SENDING','SENT'),1,0),
                    command_status='SENDING', sent_at=COALESCE(sent_at,?), version=version+1
                WHERE command_id=?
                """, Timestamp.from(now), commandId);
        jdbc.update("UPDATE device_command_outbox SET lease_until=? WHERE command_id=?",
                Timestamp.from(leaseUntil), commandId);
    }

    @Override
    public void extendLease(String commandId, Instant leaseUntil) {
        jdbc.update("UPDATE device_command_outbox SET lease_until=? WHERE command_id=?",
                Timestamp.from(leaseUntil), commandId);
    }

    @Override
    public boolean canPublish(String commandId, int version, String deviceId, Instant now) {
        Timestamp timestamp = Timestamp.from(now);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM device_command command
                    JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                    JOIN robot_device device ON device.device_id=command.device_id
                    WHERE command.command_id=? AND command.version=? AND command.command_status='SENDING'
                        AND command.device_id=? AND device.enabled AND device.credential_status='ACTIVE'
                        AND device.pending_operation_id IS NULL
                        AND outbox.expires_at>? AND outbox.lease_until>?)
                """, Boolean.class, commandId, version, deviceId, timestamp, timestamp));
    }

    @Override
    public Optional<StoredCommand> findCommand(String commandId) {
        return jdbc.query(SELECT + " WHERE command.command_id=?", this::map, commandId).stream().findFirst();
    }

    @Override
    public long countTimeouts(boolean brokerAckPresent) {
        Long value = jdbc.queryForObject("""
                SELECT COUNT(*) FROM device_command
                WHERE command_status='TIMEOUT' AND (broker_ack_at IS NULL)<>?
                """, Long.class, brokerAckPresent);
        return value == null ? 0 : value;
    }

    @Override
    public long countCommands() {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM device_command", Long.class);
        return value == null ? 0 : value;
    }

    @Override
    public List<StoredCommand> listCommands(int limit, long offset) {
        return jdbc.query(SELECT + " ORDER BY command.id LIMIT ? OFFSET ?", this::map, limit, offset);
    }

    @Override
    public Optional<String> protocolType(String deviceId) {
        return jdbc.queryForList("SELECT protocol_type FROM robot_device WHERE device_id=?", String.class, deviceId)
                .stream().findFirst();
    }

    @Override
    public boolean recordBrokerAck(String commandId, int version, Instant now) {
        return jdbc.update("""
                UPDATE device_command SET broker_ack_at=COALESCE(broker_ack_at,?),command_status='SENT'
                WHERE command_id=? AND version=? AND command_status='SENDING'
                """, Timestamp.from(now), commandId, version) != 0;
    }

    @Override
    public boolean lockFeedbackCommand(CommandFeedback event, Instant now) {
        return !jdbc.queryForList("""
                SELECT command.command_id FROM device_command command
                JOIN robot_device device ON device.device_id=command.device_id
                JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                WHERE command.command_id=? AND command.device_id=? AND device.credential_version=?
                    AND device.enabled AND device.credential_status='ACTIVE'
                    AND (command.command_status='ACKED' OR outbox.expires_at>?)
                    AND command.command_status IN ('SENDING','SENT','ACKED') FOR UPDATE
                """, String.class, event.commandId(), event.deviceId(), event.credentialVersion(),
                Timestamp.from(now)).isEmpty();
    }

    @Override
    public void recordDeviceAck(String commandId, Instant now) {
        jdbc.update("UPDATE device_command SET device_ack_at=COALESCE(device_ack_at,?) WHERE command_id=?",
                Timestamp.from(now), commandId);
    }

    @Override
    public void recordExecutionResult(String commandId, String resultJson) {
        jdbc.update("UPDATE device_command SET execution_result=COALESCE(execution_result,?) WHERE command_id=?",
                resultJson, commandId);
    }

    @Override
    public CommandRow loadCommand(String commandId) {
        return jdbc.queryForObject("""
                SELECT task_id,command_type,broker_ack_at,device_ack_at,execution_result
                FROM device_command WHERE command_id=?
                """, (row, index) -> new CommandRow(row.getString(1), row.getString(2),
                row.getString(3), row.getString(4), row.getString(5)), commandId);
    }

    @Override
    public void markAcked(String commandId) {
        jdbc.update("UPDATE device_command SET command_status='ACKED' WHERE command_id=?", commandId);
    }

    @Override
    public void markCompleted(String commandId, String status, Instant now) {
        jdbc.update("""
                UPDATE device_command SET command_status=?,execution_start_at=COALESCE(execution_start_at,device_ack_at),
                    completed_at=? WHERE command_id=?
                """, status, Timestamp.from(now), commandId);
    }

    @Override
    public List<String> pointIds(String taskId) {
        return jdbc.queryForList("SELECT point_id FROM patrol_task_point WHERE task_id=? ORDER BY sequence",
                String.class, taskId);
    }

    @Override
    public void completePoint(String taskId, String pointId, String resultJson, Instant now) {
        jdbc.update("""
                UPDATE patrol_task_point SET execution_status='COMPLETED',result=?,
                    start_time=COALESCE(start_time,?),end_time=?
                WHERE task_id=? AND point_id=?
                """, resultJson, Timestamp.from(now), Timestamp.from(now), taskId, pointId);
        JsonNode sample;
        try {
            sample = json.readTree(resultJson).path("sample");
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid point execution result",invalid);
        }
        if (sample.isNumber() && Double.isFinite(sample.asDouble()) && sample.asText().length() <= 512) {
            jdbc.update("""
                    INSERT INTO patrol_record(record_id,task_id,device_id,route_id,point_id,metric,value,result,detected_at)
                    SELECT SHA2(CONCAT(JSON_ARRAY(task_id,?,'sample')),256),task_id,device_id,route_id,?,
                           'sample',?,'COMPLETED',?
                    FROM patrol_task WHERE task_id=?
                    ON DUPLICATE KEY UPDATE record_id=patrol_record.record_id
                    """,pointId,pointId,sample.asText(),Timestamp.from(now),taskId);
        }
    }

    @Override
    public void advanceTask(String taskId, String from, String to, Instant now) {
        jdbc.update("""
                UPDATE patrol_task SET task_status=?,version=version+1,
                    start_time=IF(?='RUNNING',COALESCE(start_time,?),start_time),
                    end_time=IF(? IN ('COMPLETED','FAILED'),?,end_time)
                WHERE task_id=? AND task_status=?
                """, to, to, Timestamp.from(now), to, Timestamp.from(now), taskId, from);
    }

    @Override
    public void deleteOccupancy(String taskId) {
        jdbc.update("DELETE FROM robot_task_occupancy WHERE task_id=?", taskId);
    }

    @Override
    public boolean reconcile(String commandId) {
        return true;
    }

    private StoredCommand map(ResultSet row, int index) throws SQLException {
        try {
            Timestamp expiry = row.getTimestamp(7);
            return new StoredCommand(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                    json.readTree(row.getString(5)), row.getString(6),
                    expiry == null ? null : expiry.toInstant(), row.getInt(8), row.getInt(9));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new SQLException("Invalid persisted command payload", invalid);
        }
    }
}
