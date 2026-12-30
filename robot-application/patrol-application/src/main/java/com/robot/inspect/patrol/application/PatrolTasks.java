package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class PatrolTasks {
    public record Plan(String planId, String planName, String routeId, String cronExpression,
                       boolean enabled, int priority, int version, Instant nextFireAt) {}

    public record Point(String pointId, int sequence, String executionStatus, JsonNode snapshot) {}

    public record Task(String taskId, String taskName, String planId, String routeId, int priority,
                       String taskStatus, Instant scheduledTime, int version, List<Point> points) {}

    private final PatrolTaskRepository repository;
    private final PatrolRoutes routes;
    private final PatrolResources resources;
    private final ObjectMapper json;
    private final Clock clock;

    public PatrolTasks(PatrolTaskRepository repository, PatrolRoutes routes, PatrolResources resources,
                       ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.routes = routes;
        this.resources = resources;
        this.json = json;
        this.clock = clock;
    }

    public Plan plan(String id, boolean lock) {
        return repository.findPlan(id, lock).map(row -> new Plan(id, row.planName(), row.routeId(),
                row.cronExpression(), row.enabled(), row.priority(), row.version(), row.nextFireAt()))
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    public PageResult<Plan> plans(PageRequest page) {
        return new PageResult<>(repository.countPlans(), repository.listPlanIds(page.pageSize(), page.offset())
                .stream().map(id -> plan(id, false)).toList());
    }

    public long taskCount(String status) {
        return repository.countTasksByStatus(status);
    }

    public PageResult<Task> tasks(PageRequest page) {
        return new PageResult<>(repository.countTasks(), repository.listTaskIds(page.pageSize(), page.offset())
                .stream().map(this::task).toList());
    }

    @Transactional
    public Plan save(String id, JsonNode body) {
        String name = PatrolResources.required(body, "planName", 128);
        String routeId = PatrolResources.required(body, "routeId", 64);
        String cron = body.path("cronExpression").isNull() || !body.has("cronExpression") ? null
                : PatrolResources.required(body, "cronExpression", 128);
        Instant next = next(cron, clock.instant());
        int priority = number(body, "priority", 0);
        if (id == null) {
            routes.lock(routeId);
            id = UUID.randomUUID().toString();
            repository.insertPlan(id, name, routeId, cron, priority, next);
        } else {
            Plan current = plan(id, true);
            if (current.version() != number(body, "version", -1)) {
                throw new ResponseStatusException(CONFLICT);
            }
            routes.lock(routeId);
            repository.updatePlan(id, name, routeId, cron, priority, current.enabled() ? next : null);
        }
        return plan(id, false);
    }

    @Transactional
    public Plan enable(String id, boolean enabled) {
        Plan current = plan(id, true);
        if (current.enabled() != enabled) {
            repository.enablePlan(id, enabled, enabled ? next(current.cronExpression(), clock.instant()) : null);
        }
        return plan(id, false);
    }

    @Transactional
    public void delete(String id) {
        plan(id, true);
        if (repository.hasTasksForPlan(id)) {
            throw new ResponseStatusException(CONFLICT);
        }
        repository.deletePlan(id);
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
        Instant key = time.truncatedTo(ChronoUnit.MILLIS);
        var ids = repository.taskIdsForPlanAt(plan.planId(), key);
        return ids.isEmpty() ? create(plan.planName(), plan.planId(), plan.routeId(), plan.priority(), time, false)
                : task(ids.getFirst());
    }

    public List<String> due() {
        return repository.duePlanIds(clock.instant());
    }

    @Transactional
    public void fire(String id) {
        Plan plan = plan(id, true);
        if (!plan.enabled() || plan.nextFireAt() == null || plan.nextFireAt().isAfter(clock.instant())) {
            return;
        }
        trigger(plan, plan.nextFireAt());
        repository.updateNextFireAt(id, next(plan.cronExpression(), plan.nextFireAt()));
    }

    private Task create(String name, String plan, String routeId, int priority, Instant time, boolean allowSkip) {
        var route = routes.lock(routeId);
        resources.lock(PatrolResourceKind.MAP, route.mapId());
        if (!"ENABLED".equals(route.status()) || route.pointIds().isEmpty()
                || !"ENABLED".equals(resources.get(PatrolResourceKind.MAP, null, route.mapId()).get("status"))) {
            throw new ResponseStatusException(CONFLICT);
        }
        routes.lockPoints(route.mapId(), route.pointIds());
        String id = UUID.randomUUID().toString();
        Instant scheduled = time.truncatedTo(ChronoUnit.MILLIS);
        repository.insertTask(id, name, plan, routeId, priority, scheduled, allowSkip);
        var rows = new ArrayList<PatrolTaskRepository.PointSnapshot>();
        for (String point : route.pointIds()) {
            var snapshot = resources.get(PatrolResourceKind.POINT, route.mapId(), point);
            rows.add(new PatrolTaskRepository.PointSnapshot(point, rows.size() + 1, json.valueToTree(snapshot).toString()));
        }
        repository.insertTaskPoints(id, rows);
        return task(id);
    }

    private record State(String status, int version, boolean skipAllowed) {}

    private State lockTask(String id, int version) {
        var state = repository.lockTask(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        if (state.version() != version) {
            throw new ResponseStatusException(CONFLICT);
        }
        return new State(state.status(), state.version(), state.skipAllowed());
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
        if ("COMPLETED".equals(target) && !repository.allPointsComplete(id)) {
            throw new ResponseStatusException(CONFLICT);
        }
        repository.updateTaskStatus(id, target, clock.instant());
        return task(id);
    }

    @Transactional
    public Task applyPointTransition(String id, int version, String pointId, String target) {
        State state = lockTask(id, version);
        if (!"RUNNING".equals(state.status())) {
            throw new ResponseStatusException(CONFLICT);
        }
        String source = repository.pointStatus(id, pointId)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        PatrolState.point(source, target, state.skipAllowed());
        repository.updatePointStatus(id, pointId, target, clock.instant());
        repository.bumpTaskVersion(id);
        return task(id);
    }

    public Task task(String id) {
        var points = repository.taskPoints(id).stream().map(row -> new Point(
                row.pointId(), row.sequence(), row.executionStatus(), snapshot(row.snapshotJson()))).toList();
        var row = repository.findTask(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        return new Task(id, row.taskName(), row.planId(), row.routeId(), row.priority(), row.taskStatus(),
                row.scheduledTime(), row.version(), points);
    }

    private JsonNode snapshot(String raw) {
        try {
            return raw == null ? null : json.readTree(raw);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalStateException("Corrupt patrol point snapshot", invalid);
        }
    }

    public static int number(JsonNode body, String field, int fallback) {
        var node = body.path(field);
        if (node.isMissingNode()) {
            return fallback;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return node.intValue();
    }

    private static Instant next(String cron, Instant time) {
        if (cron == null) {
            return null;
        }
        try {
            var next = CronExpression.parse(cron).next(time.atZone(ZoneOffset.UTC));
            if (next == null) {
                throw new ResponseStatusException(BAD_REQUEST);
            }
            return next.toInstant();
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
    }
}
