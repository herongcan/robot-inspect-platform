package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class DeviceCommands {
    record Command(String commandId, String deviceId, String taskId, String commandType,
                   JsonNode payload, String commandStatus, Instant expiresAt, int retryCount, int version) {}

    private static final String SELECT = """
            SELECT command.command_id,command.device_id,command.task_id,command.command_type,command.payload,
                command.command_status,outbox.expires_at,command.retry_count,command.version
            FROM device_command command LEFT JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final int leaseSeconds;
    private final int maxRetries;

    DeviceCommands(JdbcTemplate jdbc, ObjectMapper json, Clock clock,
                   @org.springframework.beans.factory.annotation.Value("${robot.command.lease-seconds:30}") int leaseSeconds,
                   @org.springframework.beans.factory.annotation.Value("${robot.command.max-retries:3}") int maxRetries) {
        if (leaseSeconds < 1 || maxRetries < 0) {
            throw new IllegalArgumentException("Invalid command lease or retry count");
        }
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.leaseSeconds = leaseSeconds;
        this.maxRetries = maxRetries;
    }

    @Transactional
    public Command create(String device, String actor, String key, JsonNode body) {
        if (key == null || !key.matches("[!-~]{1,128}") || !body.isObject()) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        String type = PatrolResources.required(body, "commandType", 32);
        if (!type.matches("[A-Z][A-Z0-9_]*") || "PATROL".equals(type)) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        String task = body.hasNonNull("taskId") ? PatrolResources.required(body, "taskId", 64) : null;
        JsonNode payload = body.path("payload");
        if (!payload.isObject() || payload.toString().length() > 32_768) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        Instant expires = Instant.parse(PatrolResources.required(body, "expiresAt", 40))
                .truncatedTo(ChronoUnit.MILLIS);
        if (jdbc.queryForList("SELECT id FROM sys_user WHERE user_id=? FOR UPDATE", actor).isEmpty()) {
            throw new ResponseStatusException(UNAUTHORIZED);
        }
        var existing = jdbc.query(SELECT + " WHERE outbox.actor_id=? AND outbox.request_key=?",
                this::map, actor, key);
        if (!existing.isEmpty()) {
            var prior = existing.getFirst();
            if (!device.equals(prior.deviceId()) || !java.util.Objects.equals(task, prior.taskId())
                    || !type.equals(prior.commandType()) || !payload.equals(prior.payload())
                    || !expires.equals(prior.expiresAt())) {
                throw new ResponseStatusException(CONFLICT);
            }
            return prior;
        }
        Instant now = clock.instant();
        if (!expires.isAfter(now) || expires.isAfter(now.plus(1, ChronoUnit.DAYS))) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        if (task != null) {
            var assigned = jdbc.query("""
                    SELECT device_id FROM patrol_task WHERE task_id=? FOR UPDATE
                    """, (row, index) -> row.getString(1), task);
            if (assigned.isEmpty()) {
                throw new ResponseStatusException(NOT_FOUND);
            }
            if (!device.equals(assigned.getFirst())) {
                throw new ResponseStatusException(CONFLICT);
            }
        }
        var devices = jdbc.query("""
                SELECT enabled AND credential_status='ACTIVE' AND pending_operation_id IS NULL
                FROM robot_device WHERE device_id=? FOR UPDATE
                """, (row, index) -> row.getBoolean(1), device);
        if (devices.isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        if (!devices.getFirst()) {
            throw new ResponseStatusException(CONFLICT);
        }
        return enqueue(device, task, type, payload, actor, key, expires, now);
    }

    Command enqueue(String device, String task, String type, JsonNode payload,
                    String actor, String key, Instant expires, Instant now) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO device_command(command_id,device_id,task_id,command_type,payload,command_status)
                VALUES (?,?,?,?,?,'CREATED')
                """, id, device, task, type, payload.toString());
        jdbc.update("""
                INSERT INTO device_command_outbox(command_id,actor_id,request_key,expires_at,available_at)
                VALUES (?,?,?,?,?)
                """, id, actor, key, Timestamp.from(expires), Timestamp.from(now));
        return get(id);
    }

    @Transactional
    public Optional<Command> claim() {
        Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MILLIS));
        jdbc.update("""
                UPDATE device_command command
                JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                SET command.command_status='TIMEOUT', command.completed_at=?, command.version=command.version+1
                WHERE (outbox.expires_at<=? AND command.command_status IN ('CREATED','SENDING','SENT'))
                   OR (command.command_status IN ('SENDING','SENT') AND command.retry_count>=?
                       AND (outbox.lease_until IS NULL OR outbox.lease_until<=?))
                """, now, now, maxRetries, now);
        var due = jdbc.queryForList("""
                SELECT command.command_id
                FROM device_command_outbox outbox
                JOIN device_command command ON command.command_id=outbox.command_id
                WHERE outbox.available_at<=? AND outbox.expires_at>?
                  AND (command.command_status='CREATED' OR (
                      command.command_status IN ('SENDING','SENT') AND command.retry_count<?
                      AND (outbox.lease_until IS NULL OR outbox.lease_until<=?)))
                ORDER BY outbox.available_at, outbox.id LIMIT 1 FOR UPDATE SKIP LOCKED
                """, String.class, now, now, maxRetries, now);
        if (due.isEmpty()) {
            return Optional.empty();
        }
        String id = due.getFirst();
        jdbc.update("""
                UPDATE device_command SET retry_count=retry_count+IF(command_status IN ('SENDING','SENT'),1,0),
                    command_status='SENDING', sent_at=COALESCE(sent_at,?), version=version+1
                WHERE command_id=?
                """, now, id);
        jdbc.update("UPDATE device_command_outbox SET lease_until=? WHERE command_id=?",
                Timestamp.from(now.toInstant().plusSeconds(leaseSeconds)), id);
        return Optional.of(get(id));
    }

    boolean canPublish(Command claim) {
        return canPublish(claim.commandId(), claim.version(), claim.deviceId());
    }

    boolean canPublish(String id, int version, String deviceId) {
        Timestamp now = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MILLIS));
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM device_command command
                    JOIN device_command_outbox outbox ON outbox.command_id=command.command_id
                    JOIN robot_device device ON device.device_id=command.device_id
                    WHERE command.command_id=? AND command.version=? AND command.command_status='SENDING'
                        AND command.device_id=? AND device.enabled AND device.credential_status='ACTIVE'
                        AND device.pending_operation_id IS NULL
                        AND outbox.expires_at>? AND outbox.lease_until>?)
                """, Boolean.class, id, version, deviceId, now, now));
    }

    Command get(String id) {
        return jdbc.query(SELECT + " WHERE command.command_id=?", this::map, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    PageResult<Command> list(PageRequest page) {
        return new PageResult<>(jdbc.queryForObject("SELECT COUNT(*) FROM device_command", Long.class),
                jdbc.query(SELECT + " ORDER BY command.id LIMIT ? OFFSET ?", this::map, page.pageSize(), page.offset()));
    }

    private Command map(ResultSet row, int index) throws SQLException {
        try {
            Timestamp expiry = row.getTimestamp(7);
            return new Command(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                    json.readTree(row.getString(5)), row.getString(6),
                    expiry == null ? null : expiry.toInstant(), row.getInt(8), row.getInt(9));
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new SQLException("Invalid persisted command payload", invalid);
        }
    }
}
