package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class PatrolTasks {
    record Plan(String planId, String planName, String routeId, String cronExpression,
                boolean enabled, int priority, int version, Instant nextFireAt) {}
    record Point(String pointId, int sequence, String executionStatus, JsonNode snapshot) {}
    record Task(String taskId, String taskName, String planId, String routeId, int priority,
                String taskStatus, Instant scheduledTime, int version, List<Point> points) {}

    private final JdbcTemplate jdbc;
    private final PatrolRoutes routes;
    private final PatrolResources resources;
    private final ObjectMapper json;
    private final Clock clock;

    PatrolTasks(JdbcTemplate jdbc, PatrolRoutes routes, PatrolResources resources, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.routes = routes;
        this.resources = resources;
        this.json = json;
        this.clock = clock;
    }

    Plan plan(String id, boolean lock) {
        return jdbc.query("""
                SELECT plan_name,route_id,cron_expression,enabled,priority,version,next_fire_at
                FROM patrol_plan WHERE plan_id=?
                """ + (lock ? " FOR UPDATE" : ""), (row, index) -> {
            var next = row.getTimestamp(7);
            return new Plan(id, row.getString(1), row.getString(2), row.getString(3), row.getBoolean(4),
                    row.getInt(5), row.getInt(6), next == null ? null : next.toInstant());
        }, id).stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    PageResult<Plan> plans(PageRequest page) {
        return new PageResult<>(jdbc.queryForObject("SELECT COUNT(*) FROM patrol_plan", Long.class),
                jdbc.queryForList("SELECT plan_id FROM patrol_plan ORDER BY id LIMIT ? OFFSET ?", String.class,
                        page.pageSize(), page.offset()).stream().map(id -> plan(id, false)).toList());
    }

    PageResult<Task> tasks(PageRequest page) {
        return new PageResult<>(jdbc.queryForObject("SELECT COUNT(*) FROM patrol_task", Long.class),
                jdbc.queryForList("SELECT task_id FROM patrol_task ORDER BY id LIMIT ? OFFSET ?", String.class,
                        page.pageSize(), page.offset()).stream().map(this::task).toList());
    }

    @Transactional
    public Plan save(String id, JsonNode body) {
        String name = PatrolResources.required(body, "planName", 128);
        String routeId = PatrolResources.required(body, "routeId", 64);
        String cron = body.path("cronExpression").isNull() || !body.has("cronExpression") ? null
                : PatrolResources.required(body, "cronExpression", 128);
        Timestamp next = next(cron, clock.instant());
        int priority = number(body, "priority", 0);
        if (id == null) {
            routes.lock(routeId);
            id = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO patrol_plan(plan_id,plan_name,route_id,cron_expression,enabled,priority,next_fire_at)
                    VALUES(?,?,?,?,TRUE,?,?)
                    """, id, name, routeId, cron, priority, next);
        } else {
            Plan current = plan(id, true);
            if (current.version() != number(body, "version", -1)) {
                throw new ResponseStatusException(CONFLICT);
            }
            routes.lock(routeId);
            jdbc.update("""
                    UPDATE patrol_plan SET plan_name=?,route_id=?,cron_expression=?,priority=?,next_fire_at=?,version=version+1
                    WHERE plan_id=?
                    """, name, routeId, cron, priority, current.enabled() ? next : null, id);
        }
        return plan(id, false);
    }

    @Transactional
    public Plan enable(String id, boolean enabled) {
        Plan current = plan(id, true);
        if (current.enabled() != enabled) {
            jdbc.update("UPDATE patrol_plan SET enabled=?, next_fire_at=?,version=version+1 WHERE plan_id=?",
                    enabled, enabled ? next(current.cronExpression(), clock.instant()) : null, id);
        }
        return plan(id, false);
    }

    @Transactional
    public void delete(String id) {
        plan(id, true);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM patrol_task WHERE plan_id=?)",
                Boolean.class, id))) {
            throw new ResponseStatusException(CONFLICT);
        }
        jdbc.update("DELETE FROM patrol_plan WHERE plan_id=?", id);
    }

    @Transactional
    public Task manual(JsonNode body) {
        return create(PatrolResources.required(body, "taskName", 128), null,
                PatrolResources.required(body, "routeId", 64), number(body, "priority", 0), clock.instant(),
                skipPolicy(body));
    }

    private static boolean skipPolicy(JsonNode body) {
        var value = body.path("allowFailedPointSkip");
        if (value.isMissingNode()) {
            return false;
        }
        if (!value.isBoolean()) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return value.booleanValue();
    }

    @Transactional
    public Task trigger(String id, Instant time) {
        Plan plan = plan(id, true);
        if (!plan.enabled()) {
            throw new ResponseStatusException(CONFLICT);
        }
        return trigger(plan, time);
    }

    private Task trigger(Plan plan, Instant time) {
        Timestamp key = Timestamp.from(time.truncatedTo(ChronoUnit.MILLIS));
        var ids = jdbc.queryForList("SELECT task_id FROM patrol_task WHERE plan_id=? AND scheduled_time=?",
                String.class, plan.planId(), key);
return ids.isEmpty() ? create(plan.planName(), plan.planId(), plan.routeId(), plan.priority(), time, false)
                : task(ids.getFirst());
    }

    List<String> due() {
        return jdbc.queryForList("""
                SELECT plan_id FROM patrol_plan WHERE enabled AND next_fire_at<=? ORDER BY next_fire_at,id LIMIT 30
                """, String.class, Timestamp.from(clock.instant()));
    }

    @Transactional
    public void fire(String id) {
        Plan plan = plan(id, true);
        if (!plan.enabled() || plan.nextFireAt() == null || plan.nextFireAt().isAfter(clock.instant())) {
            return;
        }
        trigger(plan, plan.nextFireAt());
        jdbc.update("UPDATE patrol_plan SET next_fire_at=? WHERE plan_id=?",
                next(plan.cronExpression(), plan.nextFireAt()), id);
    }

    private Task create(String name, String plan, String routeId, int priority, Instant time, boolean allowSkip) {
        var route = routes.lock(routeId);
        resources.lock(PatrolResources.Kind.MAP, route.mapId());
        if (!"ENABLED".equals(route.status()) || route.pointIds().isEmpty()
                || !"ENABLED".equals(resources.get(PatrolResources.Kind.MAP, null, route.mapId()).get("status"))) {
            throw new ResponseStatusException(CONFLICT);
        }
        routes.lockPoints(route.mapId(), route.pointIds());
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO patrol_task(task_id,task_name,plan_id,route_id,priority,task_status,scheduled_time,
                                        allow_failed_point_skip)
                VALUES (?,?,?,?,?,'PENDING',?,?)
                """, id, name, plan, routeId, priority, Timestamp.from(time.truncatedTo(ChronoUnit.MILLIS)), allowSkip);
        var rows = new java.util.ArrayList<Object[]>();
        for (String point : route.pointIds()) {
            var snapshot = resources.get(PatrolResources.Kind.POINT, route.mapId(), point);
            rows.add(new Object[]{id, point, rows.size()+1, json.valueToTree(snapshot).toString()});
        }
        jdbc.batchUpdate("""
                INSERT INTO patrol_task_point(task_id,point_id,sequence,execution_status,point_snapshot)
                VALUES (?,?,?,'PENDING',?)
                """, rows);
        return task(id);
    }

    private record State(String status, int version, boolean skipAllowed) {}

    private State lockTask(String id, int version) {
        State state = jdbc.query("""
                SELECT task_status,version,allow_failed_point_skip FROM patrol_task WHERE task_id=? FOR UPDATE
                """, (row, index) -> new State(row.getString(1), row.getInt(2), row.getBoolean(3)), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (state.version() != version) {
            throw new ResponseStatusException(CONFLICT);
        }
        return state;
    }

    @Transactional
    public Task control(String id, int version, String action) {
        State state = lockTask(id, version);
        if ("cancel".equals(action) && "PENDING".equals(state.status())) {
            return change(id, state, "CANCELLED");
        }
        throw new ResponseStatusException(CONFLICT, "Control needs the device command path");
    }

    @Transactional
    public Task applyConfirmedTransition(String id, int version, String target) {
        return change(id, lockTask(id, version), target);
    }

    private Task change(String id, State state, String target) {
        PatrolState.task(state.status(), target);
        if ("COMPLETED".equals(target) && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM patrol_task_point WHERE task_id=?)
                    AND NOT EXISTS(SELECT 1 FROM patrol_task_point WHERE task_id=? AND execution_status
                        NOT IN ('COMPLETED','SKIPPED'))
                """, Boolean.class, id, id))) {
            throw new ResponseStatusException(CONFLICT);
        }
        var now = Timestamp.from(clock.instant());
        jdbc.update("""
                UPDATE patrol_task SET task_status=?,version=version+1,
                    start_time=IF(?='RUNNING',COALESCE(start_time,?),start_time),
                    end_time=IF(? IN ('COMPLETED','FAILED','CANCELLED'),?,end_time)
                WHERE task_id=?
                """, target, target, now, target, now, id);
        return task(id);
    }

    @Transactional
    public Task applyPointTransition(String id, int version, String pointId, String target) {
        State state = lockTask(id, version);
        if (!"RUNNING".equals(state.status())) {
            throw new ResponseStatusException(CONFLICT);
        }
        String source = jdbc.queryForList("""
                SELECT execution_status FROM patrol_task_point WHERE task_id=? AND point_id=?
                """, String.class, id, pointId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        PatrolState.point(source, target, state.skipAllowed());
        var now = Timestamp.from(clock.instant());
        jdbc.update("""
                UPDATE patrol_task_point SET execution_status=?,
                    start_time=IF(?='RUNNING',?,start_time),
                    end_time=IF(? IN ('COMPLETED','FAILED','SKIPPED'),?,end_time)
                WHERE task_id=? AND point_id=?
                """, target, target, now, target, now, id, pointId);
        jdbc.update("UPDATE patrol_task SET version=version+1 WHERE task_id=?", id);
        return task(id);
    }

    Task task(String id) {
        var points = jdbc.query("""
                SELECT point_id,sequence,execution_status,point_snapshot FROM patrol_task_point
                WHERE task_id=? ORDER BY sequence
                """, (row, index) -> new Point(row.getString(1), row.getInt(2), row.getString(3),
                snapshot(row.getString(4))), id);
        return jdbc.query("""
                SELECT task_name,plan_id,route_id,priority,task_status,scheduled_time,version
                FROM patrol_task WHERE task_id=?
                """, (row, index) -> new Task(id, row.getString(1), row.getString(2), row.getString(3),
                row.getInt(4), row.getString(5), row.getTimestamp(6).toInstant(), row.getInt(7), points), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    private JsonNode snapshot(String raw) {
        try {
            return raw == null ? null : json.readTree(raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Corrupt patrol point snapshot", invalid);
        }
    }

    static int number(JsonNode body, String field, int fallback) {
        var node = body.path(field);
        if (node.isMissingNode()) {
            return fallback;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return node.intValue();
    }

    private static Timestamp next(String cron, Instant time) {
        if (cron == null) {
            return null;
        }
        try {
            var next = CronExpression.parse(cron).next(time.atZone(ZoneOffset.UTC));
            if (next == null) {
                throw new ResponseStatusException(BAD_REQUEST);
            }
            return Timestamp.from(next.toInstant());
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
    }
}
