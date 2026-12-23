package com.robot.inspect.device;

import com.robot.inspect.common.device.DeviceBroker.Action;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

import static com.robot.inspect.device.DeviceModels.*;

@Component
public class DeviceStore {
    private static final int LEASE_SECONDS = 120;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    private final long timeoutSeconds;
    private final ApplicationEventPublisher events;

    public DeviceStore(JdbcTemplate jdbc, Clock clock, ApplicationEventPublisher events,
                       @Value("${robot.heartbeat.timeout-seconds:30}") long timeoutSeconds) {
        this.events = events;
        this.timeoutSeconds = timeoutSeconds;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    Listing list(String id, String type, String mapId, String onlineStatus, long offset, int limit) {
        long now = clock.millis();
        var filters = new StringBuilder("""
                 FROM (SELECT device.*, CASE WHEN device.enabled AND device.credential_status='ACTIVE'
                    AND heartbeat.received_ms > ? AND heartbeat.received_ms <= ?
                    THEN 'ONLINE' ELSE 'OFFLINE' END AS effective_online
                    FROM robot_device device LEFT JOIN device_heartbeat heartbeat
                      ON heartbeat.device_id=device.device_id
                     AND heartbeat.credential_version=device.credential_version) profiles WHERE 1=1
                """);
        var params = new ArrayList<Object>();
        params.add(now - timeoutSeconds * 1000);
        params.add(now);
        filter(filters, params, "device_id", id);
        filter(filters, params, "device_type", type);
        filter(filters, params, "map_id", mapId);
        filter(filters, params, "effective_online", onlineStatus);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + filters, Long.class, params.toArray());
        if (offset >= total) {
            return new Listing(total, List.of());
        }
        params.add(limit);
        params.add(offset);
        var capabilities = new HashMap<String, List<Capability>>();
        var profiles = jdbc.query("""
                SELECT device_id,device_name,device_type,manufacturer,model,protocol_type,protocol_version,
                    map_id,enabled,version,effective_online,running_status,credential_status,credential_version,
                    credential_created_at,credential_rotated_at
                """ + filters + " ORDER BY id LIMIT ? OFFSET ?", (row, index) -> {
            String deviceId = row.getString(1);
            var items = new ArrayList<Capability>();
            capabilities.put(deviceId, items);
            return new Profile(deviceId, row.getString(2), row.getString(3), row.getString(4), row.getString(5),
                    row.getString(6), row.getString(7), row.getString(8), row.getBoolean(9), row.getInt(10),
                    row.getString(11), row.getString(12), row.getString(13), row.getInt(14),
                    instant(row.getTimestamp(15)), instant(row.getTimestamp(16)), Collections.unmodifiableList(items));
        }, params.toArray());
        if (!profiles.isEmpty()) {
            String slots = String.join(",", Collections.nCopies(profiles.size(), "?"));
            jdbc.query("SELECT device_id,capability_code,capability_value FROM robot_device_capability WHERE device_id IN ("
                    + slots + ") ORDER BY id", row -> {
                capabilities.get(row.getString(1)).add(new Capability(row.getString(2), row.getString(3)));
            }, capabilities.keySet().toArray());
        }
        return new Listing(total, profiles);
    }

    private static void filter(StringBuilder filters, List<Object> params, String column, String value) {
        if (value != null) {
            filters.append(" AND ").append(column).append("=?");
            params.add(value);
        }
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    Access lock(String id) {
        return jdbc.query("""
                SELECT device_id, enabled, credential_status, credential_version, version, pending_operation_id
                FROM robot_device WHERE device_id=? FOR UPDATE
                """, (row, index) -> new Access(row.getString(1), row.getBoolean(2), row.getString(3),
                row.getInt(4), row.getInt(5), row.getString(6)), id).stream().findFirst().orElseThrow(Missing::new);
    }

    void insert(String id, Registration input) {
        requireOne(jdbc.update("""
                INSERT INTO robot_device (device_id,device_name,device_type,manufacturer,model,protocol_type,
                    protocol_version,map_id,running_status,online_status,credential_status,enabled)
                VALUES (?,?,?,?,?,?,?,?,'IDLE','OFFLINE','PENDING',TRUE)
                """, id, input.deviceName(), input.deviceType(), input.manufacturer(), input.model(),
                input.protocolType(), input.protocolVersion(), input.mapId()));
        insertCapabilities(id, input.capabilities());
    }

    void edit(String id, Edit edit) {
        requireOne(jdbc.update("""
                UPDATE robot_device SET device_name=COALESCE(?,device_name),manufacturer=COALESCE(?,manufacturer),
                    model=COALESCE(?,model),map_id=COALESCE(?,map_id),version=version+1
                WHERE device_id=? AND version=? AND pending_operation_id IS NULL
                """, edit.deviceName(), edit.manufacturer(), edit.model(), edit.mapId(), id, edit.version()));
        if (edit.capabilities() != null) {
            jdbc.update("DELETE FROM robot_device_capability WHERE device_id=?", id);
            insertCapabilities(id, edit.capabilities());
        }
    }

    private void insertCapabilities(String id, List<Capability> items) {
        if (!items.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO robot_device_capability (device_id,capability_code,capability_value) VALUES (?,?,?)",
                    items, 500, (statement, item) -> {
                        statement.setString(1, id);
                        statement.setString(2, item.capabilityCode());
                        statement.setString(3, item.capabilityValue());
                    });
        }
    }

    void enable(String id) {
        requireOne(jdbc.update("UPDATE robot_device SET enabled=TRUE,version=version+1 WHERE device_id=? AND pending_operation_id IS NULL", id));
    }

    void reserve(Operation op, String key) {
        requireOne(jdbc.update("""
                INSERT INTO device_access_operation (operation_id,device_id,action_code,request_key_hash,actor_id,
                    trace_id,expected_version,prior_status,phase,next_attempt_at)
                VALUES (?,?,?,SHA2(?,256),?,?,?,?,'IN_FLIGHT',?)
                """, op.operationId(), op.deviceId(), op.action().name(), key, op.actor().userId(), op.actor().traceId(),
                op.expectedVersion(), op.priorStatus(), after(LEASE_SECONDS)));
        requireOne(jdbc.update("""
                UPDATE robot_device SET pending_operation_id=?,credential_status='PENDING',version=version+1
                WHERE device_id=? AND pending_operation_id IS NULL AND credential_version=?
                """, op.operationId(), op.deviceId(), op.expectedVersion()));
        if (op.action() != Action.REGISTER) {
            events.publishEvent(new DeviceStatus.AccessChanging(op.deviceId()));
        }
    }

    void complete(Operation op) {
        finishPhase(op, "SUCCEEDED");
        if (op.issuesSecret()) {
            requireOne(jdbc.update("""
                    UPDATE robot_device SET credential_status='ACTIVE',credential_version=credential_version+1,
                        credential_created_at=COALESCE(credential_created_at,?),credential_rotated_at=?,
                        pending_operation_id=NULL,version=version+1
                    WHERE device_id=? AND pending_operation_id=? AND credential_version=?
                    """, after(0), op.action() == Action.ROTATE ? after(0) : null, op.deviceId(), op.operationId(), op.expectedVersion()));
        } else {
            revoke(op);
        }
    }

    void notApplied(Operation op) {
        finishPhase(op, "NOT_APPLIED");
        if (op.action() == Action.REGISTER) {
            jdbc.update("DELETE FROM robot_device_capability WHERE device_id=?", op.deviceId());
            requireOne(jdbc.update("DELETE FROM robot_device WHERE device_id=? AND pending_operation_id=? AND credential_version=0",
                    op.deviceId(), op.operationId()));
        } else {
            requireOne(jdbc.update("""
                    UPDATE robot_device SET credential_status=?,pending_operation_id=NULL,version=version+1
                    WHERE device_id=? AND pending_operation_id=? AND credential_version=?
                    """, op.priorStatus(), op.deviceId(), op.operationId(), op.expectedVersion()));
        }
    }

    boolean queueBlock(Operation op, boolean lateRisk) {
        return jdbc.update("""
                UPDATE device_access_operation SET phase='BLOCK_PENDING',next_attempt_at=?,late_write_risk=?
                WHERE operation_id=? AND phase='IN_FLIGHT'
                """, after(0), lateRisk, op.operationId()) == 1;
    }

    Operation claim(String operationId) {
        String scope = operationId == null ? "" : " AND operation_id=?";
        Object[] params = operationId == null ? new Object[]{after(0)} : new Object[]{after(0), operationId};
        var rows = jdbc.query("""
                SELECT operation_id,device_id,action_code,actor_id,trace_id,expected_version,prior_status,attempts,
                       late_write_risk,phase FROM device_access_operation
                WHERE phase IN ('IN_FLIGHT','BLOCK_PENDING','BLOCKING') AND next_attempt_at<=?
                """ + scope + " ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE", (row, index) ->
                new Operation(row.getString(1), row.getString(2), Action.valueOf(row.getString(3)),
                        new Actor(row.getString(4), row.getString(5)), row.getInt(6), row.getString(7), row.getInt(8) + 1,
                        row.getBoolean(9) || !"BLOCK_PENDING".equals(row.getString(10))), params);
        if (rows.isEmpty()) {
            return null;
        }
        Operation op = rows.getFirst();
        Access device = lock(op.deviceId());
        if (!op.operationId().equals(device.pendingOperationId()) || op.expectedVersion() != device.credentialVersion()) {
            throw new Conflict();
        }
        requireOne(jdbc.update("""
                UPDATE device_access_operation SET phase='BLOCKING',attempts=?,late_write_risk=?,next_attempt_at=?
                WHERE operation_id=?
                """, op.attempt(), op.lateWriteRisk(), after(LEASE_SECONDS), op.operationId()));
        return op;
    }

    void blockResult(Operation op, boolean confirmed, boolean manual, boolean lateRisk) {
        if (manual) {
            finishPhase(op, "MANUAL");
            requireOne(jdbc.update("""
                    UPDATE robot_device SET credential_status='QUARANTINED', version=version+1
                    WHERE device_id=? AND pending_operation_id=? AND credential_version=?
                    """, op.deviceId(), op.operationId(), op.expectedVersion()));
        } else if (confirmed) {
            finishPhase(op, "COMPENSATED");
            revoke(op);
        } else {
            requireOne(jdbc.update("""
                    UPDATE device_access_operation SET phase='BLOCK_PENDING',next_attempt_at=?,late_write_risk=?
                    WHERE operation_id=? AND phase='BLOCKING' AND attempts=?
                    """, after(10 * op.attempt()), lateRisk, op.operationId(), op.attempt()));
        }
    }

    private void revoke(Operation op) {
        requireOne(jdbc.update("""
                UPDATE robot_device SET enabled=CASE WHEN ? THEN FALSE ELSE enabled END,
                    credential_status='REVOKED',pending_operation_id=NULL,version=version+1
                WHERE device_id=? AND pending_operation_id=? AND credential_version=?
                """, op.action() == Action.DISABLE, op.deviceId(), op.operationId(), op.expectedVersion()));
    }

    private void finishPhase(Operation op, String phase) {
        requireOne(jdbc.update("""
                UPDATE device_access_operation SET phase=?,next_attempt_at=NULL
                WHERE operation_id=? AND phase=? AND attempts=?
                """, phase, op.operationId(), op.attempt() == 0 ? "IN_FLIGHT" : "BLOCKING", op.attempt()));
    }

    private Timestamp after(int seconds) {
        return Timestamp.from(clock.instant().plusSeconds(seconds));
    }

    private static void requireOne(int affected) {
        if (affected != 1) {
            throw new Conflict();
        }
    }
}
