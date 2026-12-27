package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.command.application.CommandDispatcher;
import com.robot.inspect.command.application.DispatchPolicy;
import org.springframework.beans.factory.annotation.Value;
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
public class PatrolDispatch implements TaskDispatch {
    private record Candidate(String id, double score) {}

    private final PatrolDispatchRepository repository;
    private final PatrolTasks tasks;
    private final CommandDispatcher commands;
    private final ObjectMapper json;
    private final Clock clock;
    private final DispatchPolicy strategy;
    private final long heartbeatMillis;
    private final int batteryMinimum;

    public PatrolDispatch(PatrolDispatchRepository repository, PatrolTasks tasks, CommandDispatcher commands, ObjectMapper json,
                   Clock clock, DispatchPolicy strategy,
                   @Value("${robot.heartbeat.timeout-seconds:30}") long heartbeatSeconds,
                   @Value("${robot.dispatch.minimum-battery:20}") int batteryMinimum) {
        if (batteryMinimum < 0 || batteryMinimum > 100) {
            throw new IllegalArgumentException("Invalid minimum battery");
        }
        this.repository = repository;
        this.tasks = tasks;
        this.commands = commands;
        this.json = json;
        this.clock = clock;
        this.strategy = strategy;
        this.heartbeatMillis = heartbeatSeconds * 1000;
        this.batteryMinimum = batteryMinimum;
    }

    @Override
    @Transactional
    public Optional<PatrolTasks.Task> assign(String id, Integer expectedVersion) {
        if (!repository.lockAssignment(id)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        var task = tasks.task(id);
        if (!"PENDING".equals(task.taskStatus()) || (expectedVersion != null && expectedVersion != task.version())) {
            return Optional.empty();
        }
        String map = repository.routeMapId(task.routeId());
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
        var ids = repository.idleDeviceIds(map, batteryMinimum);
        var candidates = new java.util.ArrayList<Candidate>();
        for (String device : ids) {
            var eligible = repository.lockEligibleBattery(device, map, batteryMinimum,
                    now.toEpochMilli() - heartbeatMillis, now.toEpochMilli());
            if (eligible.isEmpty() || repository.hasOccupancy(device)) {
                continue;
            }
            var capabilities = repository.capabilities(device);
            if (!capabilities.containsAll(required)) {
                continue;
            }
            var pos = repository.lastPosition(device);
            var point = points.get(0);
            double meters = Double.POSITIVE_INFINITY;
            if (pos.isPresent()) {
                meters = Math.hypot(pos.get().x() - point.path("x").asDouble(),
                        pos.get().y() - point.path("y").asDouble());
            }
            long load = repository.recentTaskCount(device);
            candidates.add(new Candidate(device, strategy.score(meters, eligible.get(), 1, load)));
        }
        var selected = candidates.stream().min(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(Candidate::id));
        if (selected.isEmpty()) {
            return Optional.empty();
        }
        String device = selected.orElseThrow().id();
        repository.insertOccupancy(device, id);
        if (!repository.markDispatching(id, device, task.version())) {
            throw new ResponseStatusException(CONFLICT);
        }
        commands.enqueue(device, id, "PATROL", payload, "system-dispatch", UUID.randomUUID().toString(),
                now.plusSeconds(180), now);
        return Optional.of(tasks.task(id));
    }

    @Override
    public List<String> pending() {
        return repository.pendingTaskIds();
    }
}
