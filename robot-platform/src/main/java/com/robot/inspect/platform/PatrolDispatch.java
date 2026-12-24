package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class PatrolDispatch {
    private record Candidate(String id, double score) {}
    private final JdbcTemplate jdbc;
    private final PatrolTasks tasks;
    private final DeviceCommands commands;
    private final ObjectMapper json;
    private final Clock clock;
    private final DefaultRobotDispatchStrategy strategy;
    private final long heartbeatMillis;
    private final int batteryMinimum;

    PatrolDispatch(JdbcTemplate jdbc, PatrolTasks tasks, DeviceCommands commands, ObjectMapper json, Clock clock,
                   DefaultRobotDispatchStrategy strategy,
                   @Value("${robot.heartbeat.timeout-seconds:30}") long heartbeatSeconds,
                   @Value("${robot.dispatch.minimum-battery:20}") int batteryMinimum) {
        if (batteryMinimum < 0 || batteryMinimum > 100) {
            throw new IllegalArgumentException("Invalid minimum battery");
        }
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.commands = commands;
        this.json = json;
        this.clock = clock;
        this.strategy = strategy;
        this.heartbeatMillis = heartbeatSeconds * 1000;
        this.batteryMinimum = batteryMinimum;
    }

    @Transactional
    public Optional<PatrolTasks.Task> assign(String id, Integer expectedVersion) {
        if (jdbc.queryForList("SELECT id FROM patrol_task WHERE task_id=? FOR UPDATE", id).isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        var task = tasks.task(id);
        if (!"PENDING".equals(task.taskStatus()) || (expectedVersion != null && expectedVersion != task.version())) {
            return Optional.empty();
        }
        String map = jdbc.queryForObject("SELECT map_id FROM patrol_route WHERE route_id=?", String.class, task.routeId());
        var required = new HashSet<String>();
        var payload = json.createObjectNode();
        var points = payload.putArray("points");
        for (var point : task.points()) {
            var snapshot = point.snapshot();
            if (snapshot == null || !snapshot.path("x").isNumber() || !snapshot.path("y").isNumber()) {
                return Optional.empty();
            }
            String type = snapshot.path("pointType").asText();
            if (!"GENERAL".equals(type)) {
                required.add(type);
            }
            points.addObject().put("pointId", point.pointId()).put("x", snapshot.path("x").asDouble())
                    .put("y", snapshot.path("y").asDouble()).put("type", type);
        }
        if (points.isEmpty()) {
            return Optional.empty();
        }
        var now = clock.instant();
        var ids = jdbc.queryForList("""
                SELECT device.device_id FROM robot_device device
                WHERE device.map_id=? AND device.enabled AND device.credential_status='ACTIVE'
                  AND device.pending_operation_id IS NULL AND device.running_status='IDLE'
                  AND device.battery_level>=? AND device.credential_version=device.telemetry_generation
                ORDER BY device.device_id
                """, String.class, map, batteryMinimum);
        var candidates = new java.util.ArrayList<Candidate>();
        for (String device : ids) {
            var eligible = jdbc.queryForList("""
                    SELECT device.battery_level FROM robot_device device
                    JOIN device_heartbeat heartbeat ON heartbeat.device_id=device.device_id
                    WHERE device.device_id=? AND device.map_id=? AND device.enabled AND device.credential_status='ACTIVE'
                        AND device.pending_operation_id IS NULL AND device.running_status='IDLE'
                        AND device.credential_version=heartbeat.credential_version
                        AND device.credential_version=device.telemetry_generation
                        AND device.battery_level>=? AND heartbeat.received_ms>? AND heartbeat.received_ms<=?
                    FOR UPDATE
                    """, Double.class, device, map, batteryMinimum, now.toEpochMilli()-heartbeatMillis, now.toEpochMilli());
            if (eligible.isEmpty() || !jdbc.queryForList("""
                    SELECT task_id FROM robot_task_occupancy WHERE device_id=? FOR UPDATE
                    """, device).isEmpty()) {
                continue;
            }
            var capabilities = jdbc.queryForList("""
                    SELECT capability_code FROM robot_device_capability WHERE device_id=?
                      AND LOWER(capability_value) IN ('true','1','yes') FOR UPDATE
                    """, String.class, device);
            if (!capabilities.containsAll(required)) {
                continue;
            }
            var pos = jdbc.queryForList("""
                    SELECT CAST(JSON_EXTRACT(execution_result,'$.points[last].x') AS DOUBLE) AS x,
                           CAST(JSON_EXTRACT(execution_result,'$.points[last].y') AS DOUBLE) AS y
                    FROM device_command WHERE device_id=? AND command_type='PATROL' AND command_status='SUCCESS'
                    ORDER BY completed_at DESC,id DESC LIMIT 1
                    """, device);
            var point = points.get(0);
            double meters = Double.POSITIVE_INFINITY;
            if (!pos.isEmpty() && pos.getFirst().get("x") instanceof Number x
                    && pos.getFirst().get("y") instanceof Number y) {
                meters = Math.hypot(x.doubleValue()-point.path("x").asDouble(), y.doubleValue()-point.path("y").asDouble());
            }
            long load = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM patrol_task WHERE device_id=?
                    AND created_at>=UTC_TIMESTAMP(3) - INTERVAL 1 HOUR
                    """, Long.class, device);
            candidates.add(new Candidate(device, strategy.score(meters, eligible.getFirst(), 1, load)));
        }
        var selected = candidates.stream().min(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(Candidate::id));
        if (selected.isEmpty()) {
            return Optional.empty();
        }
        String device = selected.orElseThrow().id();
        jdbc.update("INSERT INTO robot_task_occupancy(device_id,task_id) VALUES (?,?)", device, id);
        if (jdbc.update("""
                UPDATE patrol_task SET device_id=?,task_status='DISPATCHING',version=version+1
                WHERE task_id=? AND task_status='PENDING' AND version=?
                """, device, id, task.version()) != 1) {
            throw new ResponseStatusException(CONFLICT);
        }
        commands.enqueue(device, id, "PATROL", payload, "system-dispatch", UUID.randomUUID().toString(),
                now.plusSeconds(180), now);
        return Optional.of(tasks.task(id));
    }

    List<String> pending() {
        return jdbc.queryForList("""
                SELECT task_id FROM patrol_task WHERE task_status='PENDING' AND scheduled_time<=UTC_TIMESTAMP(3)
                ORDER BY priority DESC,scheduled_time,id LIMIT 30
                """, String.class);
    }
}
