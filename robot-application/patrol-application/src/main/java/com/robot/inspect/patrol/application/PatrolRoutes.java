package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class PatrolRoutes {
    public record Route(String routeId, String mapId, String routeName, String status, List<String> pointIds) {}

    private final PatrolRouteRepository repository;
    private final PatrolResources resources;

    public PatrolRoutes(PatrolRouteRepository repository, PatrolResources resources) {
        this.repository = repository;
        this.resources = resources;
    }

    public Route get(String id) {
        var points = repository.pointIds(id);
        var row = repository.find(id).orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
        return new Route(id, row.mapId(), row.routeName(), row.status(), points);
    }

    public PageResult<Route> list(PageRequest page) {
        var ids = repository.listIds(page.pageSize(), page.offset());
        return new PageResult<>(repository.count(), ids.stream().map(this::get).toList());
    }

    @Transactional
    public Route create(JsonNode body) {
        String mapId = PatrolResources.required(body, "mapId", 64);
        String name = PatrolResources.required(body, "routeName", 128);
        JsonNode ids = body.path("pointIds");
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 500) {
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
        resources.lock(PatrolResourceKind.MAP, mapId);
        if (!"ENABLED".equals(resources.get(PatrolResourceKind.MAP, null, mapId).get("status"))) {
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
        var points = new java.util.ArrayList<String>();
        var unique = new HashSet<String>();
        for (JsonNode item : ids) {
            String point = item.textValue();
            if (point == null || point.isBlank() || point.length() > 64 || !unique.add(point)) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            }
            points.add(point);
        }
        lockPoints(mapId, points);
        String id = UUID.randomUUID().toString();
        repository.insert(id, mapId, name);
        repository.insertPoints(id, points);
        return get(id);
    }

    public void lockPoints(String mapId, List<String> points) {
        for (String point : points.stream().sorted().toList()) {
            if (!repository.lockEnabledPoint(mapId, point)) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            }
        }
    }

    public Route lock(String id) {
        if (!repository.lockRoute(id)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        return get(id);
    }

    @Transactional
    public void delete(String id) {
        lock(id);
        if (repository.hasReferences(id)) {
            throw new ResponseStatusException(CONFLICT);
        }
        repository.deletePoints(id);
        repository.delete(id);
    }
}
