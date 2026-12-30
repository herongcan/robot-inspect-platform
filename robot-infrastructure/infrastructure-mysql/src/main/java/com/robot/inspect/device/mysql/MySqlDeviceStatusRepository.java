package com.robot.inspect.device.mysql;

import com.robot.inspect.device.DeviceStatusRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

public class MySqlDeviceStatusRepository implements DeviceStatusRepository {
    private final JdbcTemplate jdbc;

    public MySqlDeviceStatusRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<RegistrationRow> findRegistration(String id) {
        return jdbc.query("""
                SELECT protocol_type,credential_version FROM robot_device WHERE device_id=? AND enabled
                AND credential_status='ACTIVE' AND pending_operation_id IS NULL AND protocol_version='1.0'
                """, (row, index) -> new RegistrationRow(row.getString(1), row.getInt(2)), id).stream().findFirst();
    }

    @Override
    public Optional<GateRow> findGate(String id) {
        return jdbc.query("""
                SELECT credential_version,status_revision,running_status,
                       enabled AND credential_status='ACTIVE' AND pending_operation_id IS NULL
                FROM robot_device WHERE device_id=?
                """, (row, index) -> new GateRow(row.getInt(1), row.getLong(2), row.getString(3), row.getBoolean(4)),
                id).stream().findFirst();
    }

    @Override
    public AvailabilityRow availability(long sinceMillis, long nowMillis) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN heartbeat.received_ms > ? AND heartbeat.received_ms <= ? THEN 1 ELSE 0 END), 0),
                       COUNT(*)
                FROM robot_device device
                LEFT JOIN device_heartbeat heartbeat ON heartbeat.device_id=device.device_id
                    AND heartbeat.credential_version=device.credential_version
                WHERE device.enabled AND device.credential_status='ACTIVE' AND device.pending_operation_id IS NULL
                """, (row, index) -> new AvailabilityRow(row.getLong(1), row.getLong(2)), sinceMillis, nowMillis);
    }

    @Override
    public Optional<StateRow> loadState(String id) {
        return jdbc.query("""
                SELECT device.credential_version,device.status_revision,heartbeat.heartbeat_sequence,
                       heartbeat.received_ms,IF(device.telemetry_generation=device.credential_version,
                       device.battery_level,NULL)
                FROM robot_device device LEFT JOIN device_heartbeat heartbeat
                  ON heartbeat.device_id=device.device_id AND heartbeat.credential_version=device.credential_version
                WHERE device.device_id=? AND device.enabled AND device.credential_status='ACTIVE'
                """, (row, index) -> new StateRow(row.getInt(1), row.getLong(2), row.getLong(3), row.getLong(4),
                row.getObject(5, Integer.class)), id).stream().findFirst();
    }

    @Override
    public boolean reserveReceipt(String id, int generation, String messageId, long receivedMillis) {
        var active = jdbc.query("""
                SELECT device_id FROM robot_device WHERE device_id=? AND enabled=TRUE
                AND credential_status='ACTIVE' AND credential_version=? AND pending_operation_id IS NULL
                AND COALESCE(credential_rotated_at,credential_created_at)<=? FOR UPDATE
                """, (row, index) -> row.getString(1), id, generation,
                Timestamp.from(Instant.ofEpochMilli(receivedMillis)));
        if (!active.contains(id)) {
            return false;
        }
        try {
            jdbc.update("INSERT INTO device_uplink_receipt(device_id,message_id) VALUES (?,?)", id, messageId);
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
        return true;
    }

    @Override
    public boolean updateTelemetry(String id, int generation, long sequence, long eventMillis, int battery) {
        return jdbc.update("""
                UPDATE robot_device SET telemetry_generation=?,telemetry_sequence=?,telemetry_event_ms=?,
                    battery_level=?,status_revision=status_revision+1
                WHERE device_id=? AND (telemetry_generation IS NULL OR telemetry_generation<>?
                    OR (telemetry_sequence<? AND telemetry_event_ms<=?))
                """, generation, sequence, eventMillis, battery, id, generation, sequence, eventMillis) == 1;
    }

    @Override
    public Optional<SnapshotRow> loadHeartbeat(String id) {
        return jdbc.query("""
                SELECT credential_version,message_id,heartbeat_sequence,event_ms,received_ms
                FROM device_heartbeat WHERE device_id=?
                """, (row, index) -> new SnapshotRow(row.getInt(1), row.getString(2), row.getLong(3),
                row.getLong(4), row.getLong(5)), id).stream().findFirst();
    }

    @Override
    public void incrementRevision(String id) {
        jdbc.update("UPDATE robot_device SET status_revision=status_revision+1 WHERE device_id=?", id);
    }

    @Override
    public boolean insertHeartbeat(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis) {
        return jdbc.update("""
                INSERT INTO device_heartbeat(device_id,credential_version,message_id,heartbeat_sequence,event_ms,received_ms)
                VALUES (?,?,?,?,?,?)
                """, id, generation, messageId, sequence, eventMillis, receivedMillis) == 1;
    }

    @Override
    public boolean updateHeartbeat(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis) {
        return jdbc.update("""
                UPDATE device_heartbeat SET credential_version=?,message_id=?,heartbeat_sequence=?,
                event_ms=?,received_ms=?,version=version+1 WHERE device_id=?
                """, generation, messageId, sequence, eventMillis, receivedMillis, id) == 1;
    }
}
