package com.robot.inspect.patrol.mysql;

import com.robot.inspect.patrol.application.PatrolDispatchRepository;
import com.robot.inspect.patrol.application.PatrolResourceKind;
import com.robot.inspect.patrol.application.PatrolResourceRepository;
import com.robot.inspect.patrol.application.PatrolRouteRepository;
import com.robot.inspect.patrol.application.PatrolTaskRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class MySqlPatrolRepository implements PatrolResourceRepository, PatrolRouteRepository,
        PatrolTaskRepository, PatrolDispatchRepository {
    private final JdbcTemplate jdbc;

    public MySqlPatrolRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Map<String, Object>> find(PatrolResourceKind kind, String parent, String id) {
        String sql = "SELECT * FROM " + table(kind) + " WHERE " + key(kind) + "=?"
                + (parent == null ? "" : " AND map_id=?");
        Object[] args = parent == null ? new Object[]{id} : new Object[]{id, parent};
        return jdbc.queryForList(sql, args).stream().findFirst();
    }

    @Override
    public long count(PatrolResourceKind kind, String parent) {
        String where = parent == null ? "" : " WHERE map_id=?";
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table(kind) + where, Long.class,
                parent == null ? new Object[]{} : new Object[]{parent});
        return value == null ? 0 : value;
    }

    @Override
    public List<Map<String, Object>> list(PatrolResourceKind kind, String parent, int limit, long offset) {
        String where = parent == null ? "" : " WHERE map_id=?";
        Object[] args = parent == null ? new Object[]{limit, offset} : new Object[]{parent, limit, offset};
        return jdbc.queryForList("SELECT * FROM " + table(kind) + where + " ORDER BY id LIMIT ? OFFSET ?", args);
    }

    @Override
    public void insert(PatrolResourceKind kind, Map<String, Object> values) {
        String columns = String.join(",", values.keySet());
        String placeholders = String.join(",", java.util.Collections.nCopies(values.size(), "?"));
        jdbc.update("INSERT INTO " + table(kind) + "(" + columns + ") VALUES (" + placeholders + ")",
                values.values().toArray());
    }

    @Override
    public int update(PatrolResourceKind kind, String id, Map<String, Object> values) {
        String assignments = String.join(",", values.keySet().stream().map(column -> column + "=?").toList());
        var args = new ArrayList<>(values.values());
        args.add(id);
        return jdbc.update("UPDATE " + table(kind) + " SET " + assignments + " WHERE " + key(kind) + "=?",
                args.toArray());
    }

    @Override
    public boolean lock(PatrolResourceKind kind, String id) {
        return !jdbc.queryForList("SELECT id FROM " + table(kind) + " WHERE " + key(kind) + "=? FOR UPDATE", id)
                .isEmpty();
    }

    @Override
    public boolean lockArea(String areaId, String mapId) {
        return !jdbc.queryForList("SELECT id FROM robot_area WHERE area_id=? AND map_id=? FOR UPDATE",
                areaId, mapId).isEmpty();
    }

    @Override
    public int setEnabled(PatrolResourceKind kind, String id, boolean enabled) {
        if (kind == PatrolResourceKind.POINT) {
            return jdbc.update("UPDATE robot_point SET enabled=? WHERE point_id=?", enabled, id);
        }
        return jdbc.update("UPDATE " + table(kind) + " SET status=? WHERE " + key(kind) + "=?",
                enabled ? "ENABLED" : "DISABLED", id);
    }

    @Override
    public boolean hasReferences(PatrolResourceKind kind, String id) {
        return switch (kind) {
            case MAP -> Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM robot_area WHERE map_id=?)
                        OR EXISTS(SELECT 1 FROM robot_point WHERE map_id=?)
                        OR EXISTS(SELECT 1 FROM patrol_route WHERE map_id=?)
                        OR EXISTS(SELECT 1 FROM robot_device WHERE map_id=?)
                    """, Boolean.class, id, id, id, id));
            case AREA -> Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM robot_point WHERE area_id=?)", Boolean.class, id));
            case POINT -> Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM patrol_route_point WHERE point_id=?)
                        OR EXISTS(SELECT 1 FROM patrol_task_point WHERE point_id=?)
                        OR EXISTS(SELECT 1 FROM patrol_record WHERE point_id=?)
                    """, Boolean.class, id, id, id));
        };
    }

    @Override
    public int delete(PatrolResourceKind kind, String id) {
        return jdbc.update("DELETE FROM " + table(kind) + " WHERE " + key(kind) + "=?", id);
    }

    private static String table(PatrolResourceKind kind) {
        return switch (kind) {
            case MAP -> "robot_map";
            case AREA -> "robot_area";
            case POINT -> "robot_point";
        };
    }

    private static String key(PatrolResourceKind kind) {
        return switch (kind) {
            case MAP -> "map_id";
            case AREA -> "area_id";
            case POINT -> "point_id";
        };
    }

    @Override
    public List<String> pointIds(String routeId) {
        return jdbc.queryForList("SELECT point_id FROM patrol_route_point WHERE route_id=? ORDER BY sequence",
                String.class, routeId);
    }

    @Override
    public Optional<RouteRow> find(String routeId) {
        return jdbc.query("""
                SELECT map_id, route_name, status FROM patrol_route WHERE route_id=?
                """, (row, index) -> new RouteRow(row.getString(1), row.getString(2), row.getString(3)), routeId)
                .stream().findFirst();
    }

    @Override
    public long count() {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM patrol_route", Long.class);
        return value == null ? 0 : value;
    }

    @Override
    public List<String> listIds(int limit, long offset) {
        return jdbc.queryForList("SELECT route_id FROM patrol_route ORDER BY id LIMIT ? OFFSET ?",
                String.class, limit, offset);
    }

    @Override
    public void insert(String id, String mapId, String name) {
        jdbc.update("INSERT INTO patrol_route(route_id,map_id,route_name,status) VALUES (?,?,?,'ENABLED')",
                id, mapId, name);
    }

    @Override
    public void insertPoints(String routeId, List<String> pointIds) {
        var rows = new ArrayList<Object[]>();
        for (int index = 0; index < pointIds.size(); index++) {
            rows.add(new Object[]{routeId, pointIds.get(index), index + 1});
        }
        if (!rows.isEmpty()) {
            jdbc.batchUpdate("INSERT INTO patrol_route_point(route_id,point_id,sequence) VALUES (?,?,?)", rows);
        }
    }

    @Override
    public boolean lockRoute(String routeId) {
        return !jdbc.queryForList("SELECT id FROM patrol_route WHERE route_id=? FOR UPDATE", routeId).isEmpty();
    }

    @Override
    public boolean lockEnabledPoint(String mapId, String pointId) {
        return !jdbc.queryForList("""
                SELECT id FROM robot_point WHERE point_id=? AND map_id=? AND enabled FOR UPDATE
                """, pointId, mapId).isEmpty();
    }

    @Override
    public boolean hasReferences(String routeId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM patrol_plan WHERE route_id=?)
                    OR EXISTS(SELECT 1 FROM patrol_task WHERE route_id=?)
                    OR EXISTS(SELECT 1 FROM patrol_record WHERE route_id=?)
                """, Boolean.class, routeId, routeId, routeId));
    }

    @Override
    public void deletePoints(String routeId) {
        jdbc.update("DELETE FROM patrol_route_point WHERE route_id=?", routeId);
    }

    @Override
    public void delete(String routeId) {
        jdbc.update("DELETE FROM patrol_route WHERE route_id=?", routeId);
    }

    @Override
    public Optional<PlanRow> findPlan(String planId, boolean lock) {
        return jdbc.query("""
                SELECT plan_name,route_id,cron_expression,enabled,priority,version,next_fire_at
                FROM patrol_plan WHERE plan_id=?
                """ + (lock ? " FOR UPDATE" : ""), (row, index) -> {
                    var next = row.getTimestamp(7);
                    return new PlanRow(row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4),
                            row.getInt(5), row.getInt(6), next == null ? null : next.toInstant());
                }, planId).stream().findFirst();
    }

    @Override
    public long countPlans() {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM patrol_plan", Long.class);
        return value == null ? 0 : value;
    }

    @Override
    public List<String> listPlanIds(int limit, long offset) {
        return jdbc.queryForList("SELECT plan_id FROM patrol_plan ORDER BY id LIMIT ? OFFSET ?",
                String.class, limit, offset);
    }

    @Override
    public void insertPlan(String id, String name, String routeId, String cron, int priority, Instant nextFireAt) {
        jdbc.update("""
                INSERT INTO patrol_plan(plan_id,plan_name,route_id,cron_expression,enabled,priority,next_fire_at)
                VALUES(?,?,?,?,TRUE,?,?)
                """, id, name, routeId, cron, priority, timestamp(nextFireAt));
    }

    @Override
    public int updatePlan(String id, String name, String routeId, String cron, int priority, Instant nextFireAt) {
        return jdbc.update("""
                UPDATE patrol_plan SET plan_name=?,route_id=?,cron_expression=?,priority=?,next_fire_at=?,version=version+1
                WHERE plan_id=?
                """, name, routeId, cron, priority, timestamp(nextFireAt), id);
    }

    @Override
    public int enablePlan(String id, boolean enabled, Instant nextFireAt) {
        return jdbc.update("UPDATE patrol_plan SET enabled=?, next_fire_at=?,version=version+1 WHERE plan_id=?",
                enabled, timestamp(nextFireAt), id);
    }

    @Override
    public void deletePlan(String id) {
        jdbc.update("DELETE FROM patrol_plan WHERE plan_id=?", id);
    }

    @Override
    public boolean hasTasksForPlan(String planId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM patrol_task WHERE plan_id=?)", Boolean.class, planId));
    }

    @Override
    public List<String> duePlanIds(Instant now) {
        return jdbc.queryForList("""
                SELECT plan_id FROM patrol_plan WHERE enabled AND next_fire_at<=? ORDER BY next_fire_at,id LIMIT 30
                """, String.class, Timestamp.from(now));
    }

    @Override
    public void updateNextFireAt(String planId, Instant nextFireAt) {
        jdbc.update("UPDATE patrol_plan SET next_fire_at=? WHERE plan_id=?", timestamp(nextFireAt), planId);
    }

    @Override
    public List<String> taskIdsForPlanAt(String planId, Instant scheduledTime) {
        return jdbc.queryForList("SELECT task_id FROM patrol_task WHERE plan_id=? AND scheduled_time=?",
                String.class, planId, Timestamp.from(scheduledTime));
    }

    @Override
    public long countTasksByStatus(String status) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM patrol_task WHERE task_status=?",
                Long.class, status);
        return value == null ? 0 : value;
    }

    @Override
    public long countTasks() {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM patrol_task", Long.class);
        return value == null ? 0 : value;
    }

    @Override
    public List<String> listTaskIds(int limit, long offset) {
        return jdbc.queryForList("SELECT task_id FROM patrol_task ORDER BY id LIMIT ? OFFSET ?",
                String.class, limit, offset);
    }

    @Override
    public Optional<TaskRow> findTask(String taskId) {
        return jdbc.query("""
                SELECT task_name,plan_id,route_id,priority,task_status,scheduled_time,version
                FROM patrol_task WHERE task_id=?
                """, (row, index) -> new TaskRow(row.getString(1), row.getString(2), row.getString(3), row.getInt(4),
                row.getString(5), row.getTimestamp(6).toInstant(), row.getInt(7)), taskId).stream().findFirst();
    }

    @Override
    public List<PointRow> taskPoints(String taskId) {
        return jdbc.query("""
                SELECT point_id,sequence,execution_status,point_snapshot FROM patrol_task_point
                WHERE task_id=? ORDER BY sequence
                """, (row, index) -> new PointRow(row.getString(1), row.getInt(2), row.getString(3),
                row.getString(4)), taskId);
    }

    @Override
    public Optional<TaskStateRow> lockTask(String taskId) {
        return jdbc.query("""
                SELECT task_status,version,allow_failed_point_skip FROM patrol_task WHERE task_id=? FOR UPDATE
                """, (row, index) -> new TaskStateRow(row.getString(1), row.getInt(2), row.getBoolean(3)), taskId)
                .stream().findFirst();
    }

    @Override
    public boolean allPointsComplete(String taskId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM patrol_task_point WHERE task_id=?)
                    AND NOT EXISTS(SELECT 1 FROM patrol_task_point WHERE task_id=? AND execution_status
                        NOT IN ('COMPLETED','SKIPPED'))
                """, Boolean.class, taskId, taskId));
    }

    @Override
    public void updateTaskStatus(String taskId, String target, Instant now) {
        jdbc.update("""
                UPDATE patrol_task SET task_status=?,version=version+1,
                    start_time=IF(?='RUNNING',COALESCE(start_time,?),start_time),
                    end_time=IF(? IN ('COMPLETED','FAILED','CANCELLED'),?,end_time)
                WHERE task_id=?
                """, target, target, timestamp(now), target, timestamp(now), taskId);
    }

    @Override
    public void bumpTaskVersion(String taskId) {
        jdbc.update("UPDATE patrol_task SET version=version+1 WHERE task_id=?", taskId);
    }

    @Override
    public Optional<String> pointStatus(String taskId, String pointId) {
        return jdbc.queryForList("""
                SELECT execution_status FROM patrol_task_point WHERE task_id=? AND point_id=?
                """, String.class, taskId, pointId).stream().findFirst();
    }

    @Override
    public void updatePointStatus(String taskId, String pointId, String target, Instant now) {
        jdbc.update("""
                UPDATE patrol_task_point SET execution_status=?,
                    start_time=IF(?='RUNNING',?,start_time),
                    end_time=IF(? IN ('COMPLETED','FAILED','SKIPPED'),?,end_time)
                WHERE task_id=? AND point_id=?
                """, target, target, timestamp(now), target, timestamp(now), taskId, pointId);
    }

    @Override
    public void insertTask(String id, String name, String planId, String routeId, int priority,
                           Instant scheduledTime, boolean allowSkip) {
        jdbc.update("""
                INSERT INTO patrol_task(task_id,task_name,plan_id,route_id,priority,task_status,scheduled_time,
                                        allow_failed_point_skip)
                VALUES (?,?,?,?,?,'PENDING',?,?)
                """, id, name, planId, routeId, priority, timestamp(scheduledTime), allowSkip);
    }

    @Override
    public void insertTaskPoints(String taskId, List<PointSnapshot> points) {
        if (points.isEmpty()) {
            return;
        }
        var rows = new ArrayList<Object[]>();
        for (var point : points) {
            rows.add(new Object[]{taskId, point.pointId(), point.sequence(), point.snapshotJson()});
        }
        jdbc.batchUpdate("""
                INSERT INTO patrol_task_point(task_id,point_id,sequence,execution_status,point_snapshot)
                VALUES (?,?,?,'PENDING',?)
                """, rows);
    }

    @Override
    public boolean lockAssignment(String taskId) {
        return !jdbc.queryForList("SELECT id FROM patrol_task WHERE task_id=? FOR UPDATE", taskId).isEmpty();
    }

    @Override
    public String routeMapId(String routeId) {
        return jdbc.queryForObject("SELECT map_id FROM patrol_route WHERE route_id=?", String.class, routeId);
    }

    @Override
    public List<String> idleDeviceIds(String mapId, int minimumBattery) {
        return jdbc.queryForList("""
                SELECT device.device_id FROM robot_device device
                WHERE device.map_id=? AND device.enabled AND device.credential_status='ACTIVE'
                  AND device.pending_operation_id IS NULL AND device.running_status='IDLE'
                  AND device.battery_level>=? AND device.credential_version=device.telemetry_generation
                ORDER BY device.device_id
                """, String.class, mapId, minimumBattery);
    }

    @Override
    public Optional<Double> lockEligibleBattery(String deviceId, String mapId, int minimumBattery,
                                                long heartbeatAfter, long now) {
        return jdbc.queryForList("""
                SELECT device.battery_level FROM robot_device device
                JOIN device_heartbeat heartbeat ON heartbeat.device_id=device.device_id
                WHERE device.device_id=? AND device.map_id=? AND device.enabled AND device.credential_status='ACTIVE'
                    AND device.pending_operation_id IS NULL AND device.running_status='IDLE'
                    AND device.credential_version=heartbeat.credential_version
                    AND device.credential_version=device.telemetry_generation
                    AND device.battery_level>=? AND heartbeat.received_ms>? AND heartbeat.received_ms<=?
                FOR UPDATE
                """, Double.class, deviceId, mapId, minimumBattery, heartbeatAfter, now).stream().findFirst();
    }

    @Override
    public boolean hasOccupancy(String deviceId) {
        return !jdbc.queryForList("SELECT task_id FROM robot_task_occupancy WHERE device_id=? FOR UPDATE", deviceId)
                .isEmpty();
    }

    @Override
    public List<String> capabilities(String deviceId) {
        return jdbc.queryForList("""
                SELECT capability_code FROM robot_device_capability WHERE device_id=?
                  AND LOWER(capability_value) IN ('true','1','yes') FOR UPDATE
                """, String.class, deviceId);
    }

    @Override
    public Optional<Position> lastPosition(String deviceId) {
        return jdbc.queryForList("""
                SELECT CAST(JSON_EXTRACT(execution_result,'$.points[last].x') AS DOUBLE) AS x,
                       CAST(JSON_EXTRACT(execution_result,'$.points[last].y') AS DOUBLE) AS y
                FROM device_command WHERE device_id=? AND command_type='PATROL' AND command_status='SUCCESS'
                ORDER BY completed_at DESC,id DESC LIMIT 1
                """, deviceId).stream().findFirst().flatMap(row -> {
                    if (row.get("x") instanceof Number x && row.get("y") instanceof Number y) {
                        return Optional.of(new Position(x.doubleValue(), y.doubleValue()));
                    }
                    return Optional.empty();
                });
    }

    @Override
    public long recentTaskCount(String deviceId) {
        Long value = jdbc.queryForObject("""
                SELECT COUNT(*) FROM patrol_task WHERE device_id=?
                AND created_at>=UTC_TIMESTAMP(3) - INTERVAL 1 HOUR
                """, Long.class, deviceId);
        return value == null ? 0 : value;
    }

    @Override
    public void insertOccupancy(String deviceId, String taskId) {
        jdbc.update("INSERT INTO robot_task_occupancy(device_id,task_id) VALUES (?,?)", deviceId, taskId);
    }

    @Override
    public boolean markDispatching(String taskId, String deviceId, int version) {
        return jdbc.update("""
                UPDATE patrol_task SET device_id=?,task_status='DISPATCHING',version=version+1
                WHERE task_id=? AND task_status='PENDING' AND version=?
                """, deviceId, taskId, version) == 1;
    }

    @Override
    public List<String> pendingTaskIds() {
        return jdbc.queryForList("""
                SELECT task_id FROM patrol_task WHERE task_status='PENDING' AND scheduled_time<=UTC_TIMESTAMP(3)
                ORDER BY priority DESC,scheduled_time,id LIMIT 30
                """, String.class);
    }

    private static Timestamp timestamp(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }
}
