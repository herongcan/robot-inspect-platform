package com.robot.inspect.device;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class DeviceStatus {
    public record View(String deviceId, String onlineStatus, String runningStatus) {}
    public record AccessChanging(String deviceId) {}

    record Snapshot(int generation, HeartbeatWatermark heartbeat) {
        boolean online(int current, Instant now, Duration timeout) {
            return generation == current && heartbeat.online(now, timeout);
        }
    }

    public record State(int generation, long revision, long sequence, long received, Integer battery) {}
    public interface Cache {
        Optional<State> get(String id);
        void put(String id, State state, long deadline);
    }
    private record Gate(int generation, long revision, String running, boolean active) {}

    private final JdbcTemplate jdbc;
    private final Optional<Cache> cache;
    private final Clock clock;
    private final Duration timeout;

    public DeviceStatus(JdbcTemplate jdbc, Optional<Cache> cache, Clock clock,
                        @Value("${robot.heartbeat.timeout-seconds:30}") long seconds) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("Heartbeat timeout must be positive");
        }
        this.jdbc = jdbc;
        this.cache = cache;
        this.clock = clock;
        this.timeout = Duration.ofSeconds(seconds);
    }

    public record Registration(String protocolType, int credentialVersion) {}

    public Optional<Registration> registration(String id) {
        return jdbc.query("""
                SELECT protocol_type,credential_version FROM robot_device WHERE device_id=? AND enabled
                AND credential_status='ACTIVE' AND pending_operation_id IS NULL AND protocol_version='1.0'
                """, (row, index) -> new Registration(row.getString(1), row.getInt(2)), id).stream().findFirst();
    }

    public View read(String id) {
        if (!id.matches("rb-[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid device ID");
        }
        Gate gate = jdbc.query("""
                SELECT credential_version,status_revision,running_status,
                       enabled AND credential_status='ACTIVE' AND pending_operation_id IS NULL
                FROM robot_device WHERE device_id=?
                """, (row, index) -> new Gate(row.getInt(1), row.getLong(2), row.getString(3), row.getBoolean(4)),
                id).stream().findFirst().orElseThrow(DeviceModels.Missing::new);
        if (!gate.active()) {
            return new View(id, "OFFLINE", gate.running());
        }
        State state = cache.flatMap(adapter -> adapter.get(id))
                .filter(value -> value.generation() == gate.generation() && value.revision() == gate.revision())
                .orElseGet(() -> refresh(id));
        long now = clock.millis();
        boolean online = state.generation() == gate.generation() && state.received() > 0
                && state.received() <= now && now - state.received() < timeout.toMillis();
        return new View(id, online ? "ONLINE" : "OFFLINE", gate.running());
    }

    public State refresh(String id) {
        State state = jdbc.query("""
                SELECT device.credential_version,device.status_revision,heartbeat.heartbeat_sequence,
                       heartbeat.received_ms,IF(device.telemetry_generation=device.credential_version,
                       device.battery_level,NULL)
                FROM robot_device device LEFT JOIN device_heartbeat heartbeat
                  ON heartbeat.device_id=device.device_id AND heartbeat.credential_version=device.credential_version
                WHERE device.device_id=? AND device.enabled AND device.credential_status='ACTIVE'
                """, (row, index) -> new State(row.getInt(1), row.getLong(2), row.getLong(3), row.getLong(4),
                row.getObject(5, Integer.class)), id).stream().findFirst().orElse(new State(0, 0, 0, 0, null));
        if (state.received() > 0) {
            cache.ifPresent(adapter -> adapter.put(id, state, state.received() + timeout.toMillis()));
        }
        return state;
    }

    private boolean reserve(String id, int generation, String messageId, long receivedMillis) {
        var active = jdbc.query("""
                SELECT device_id FROM robot_device WHERE device_id=? AND enabled=TRUE
                AND credential_status='ACTIVE' AND credential_version=? AND pending_operation_id IS NULL
                AND COALESCE(credential_rotated_at,credential_created_at)<=? FOR UPDATE
                """, (row, index) -> row.getString(1), id, generation,
                java.sql.Timestamp.from(Instant.ofEpochMilli(receivedMillis)));
        if (!active.contains(id)) {
            return false;
        }
        try {
            jdbc.update("INSERT INTO device_uplink_receipt(device_id,message_id) VALUES (?,?)", id, messageId);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return false;
        }
        return true;
    }

    @Transactional
    public boolean acceptTelemetry(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis, int battery) {
        if (sequence <= 0 || eventMillis <= 0 || battery < 0 || battery > 100) {
            throw new IllegalArgumentException("Invalid telemetry");
        }
        return reserve(id, generation, messageId, receivedMillis) && jdbc.update("""
                UPDATE robot_device SET telemetry_generation=?,telemetry_sequence=?,telemetry_event_ms=?,
                    battery_level=?,status_revision=status_revision+1
                WHERE device_id=? AND (telemetry_generation IS NULL OR telemetry_generation<>?
                    OR (telemetry_sequence<? AND telemetry_event_ms<=?))
                """, generation, sequence, eventMillis, battery, id, generation, sequence, eventMillis) == 1;
    }

    private Optional<Snapshot> load(String id) {
        return jdbc.query("""
                SELECT credential_version,message_id,heartbeat_sequence,event_ms,received_ms
                FROM device_heartbeat WHERE device_id=?
                """, (row, index) -> new Snapshot(row.getInt(1), new HeartbeatWatermark(
                row.getString(2), row.getLong(3), row.getLong(4), Instant.ofEpochMilli(row.getLong(5)))), id)
                .stream().findFirst();
    }

    @Transactional
    public boolean acceptHeartbeat(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis) {
        if (messageId == null || messageId.isBlank() || messageId.length() > 128
                || sequence <= 0 || eventMillis <= 0 || receivedMillis <= 0 || receivedMillis > clock.millis()) {
            throw new IllegalArgumentException("Invalid heartbeat metadata");
        }
        if (!reserve(id, generation, messageId, receivedMillis)) {
            return false;
        }
        var next = new HeartbeatWatermark(messageId, sequence, eventMillis, Instant.ofEpochMilli(receivedMillis));
        var prior = load(id);
        if (prior.isPresent() && prior.get().generation() == generation && !prior.get().heartbeat().accepts(next)) {
            return false;
        }
        jdbc.update("UPDATE robot_device SET status_revision=status_revision+1 WHERE device_id=?", id);
        if (prior.isEmpty()) {
            return jdbc.update("""
                    INSERT INTO device_heartbeat(device_id,credential_version,message_id,heartbeat_sequence,event_ms,received_ms)
                    VALUES (?,?,?,?,?,?)
                    """, id, generation, messageId, sequence, eventMillis, receivedMillis) == 1;
        }
        return jdbc.update("""
                UPDATE device_heartbeat SET credential_version=?,message_id=?,heartbeat_sequence=?,
                event_ms=?,received_ms=?,version=version+1 WHERE device_id=?
                """, generation, messageId, sequence, eventMillis, receivedMillis, id) == 1;
    }
}
