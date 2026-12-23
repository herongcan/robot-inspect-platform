package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class PatrolRoutes {
    record Route(String routeId, String mapId, String routeName, String status, List<String> pointIds) {}

    private final JdbcTemplate jdbc;
    private final PatrolResources resources;

    PatrolRoutes(JdbcTemplate jdbc, PatrolResources resources) {
        this.jdbc = jdbc;
        this.resources = resources;
    }

    Route get(String id) {
        var points = jdbc.queryForList("SELECT point_id FROM patrol_route_point WHERE route_id=? ORDER BY sequence",
                String.class, id);
        return jdbc.query("""
                SELECT map_id, route_name, status FROM patrol_route WHERE route_id=?
                """, (row, index) -> new Route(id, row.getString(1), row.getString(2), row.getString(3), points), id)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    PageResult<Route> list(PageRequest page) {
        var ids = jdbc.queryForList("SELECT route_id FROM patrol_route ORDER BY id LIMIT ? OFFSET ?",
                String.class, page.pageSize(), page.offset());
        return new PageResult<>(jdbc.queryForObject("SELECT COUNT(*) FROM patrol_route", Long.class),
                ids.stream().map(this::get).toList());
    }

    @Transactional
    public Route create(JsonNode body) {
        String mapId = PatrolResources.required(body, "mapId", 64);
        String name = PatrolResources.required(body, "routeName", 128);
        JsonNode ids = body.path("pointIds");
        if (!ids.isArray() || ids.isEmpty() || ids.size() > 500) {
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        }
        resources.lock(PatrolResources.Kind.MAP, mapId);
        if (!"ENABLED".equals(resources.get(PatrolResources.Kind.MAP, null, mapId).get("status"))) {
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
        jdbc.update("INSERT INTO patrol_route(route_id,map_id,route_name,status) VALUES (?,?,?,'ENABLED')",
                id, mapId, name);
        var rows = new java.util.ArrayList<Object[]>();
        for (int index = 0; index < points.size(); index++) {
            rows.add(new Object[]{id, points.get(index), index+1});
        }
        jdbc.batchUpdate("INSERT INTO patrol_route_point(route_id,point_id,sequence) VALUES (?,?,?)", rows);
        return get(id);
    }

    void lockPoints(String mapId, List<String> points) {
        for (String point : points.stream().sorted().toList()) {
            if (jdbc.queryForList("""
                    SELECT id FROM robot_point WHERE point_id=? AND map_id=? AND enabled FOR UPDATE
                    """, point, mapId).isEmpty()) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            }
        }
    }

    Route lock(String id) {
        if (jdbc.queryForList("SELECT id FROM patrol_route WHERE route_id=? FOR UPDATE", id).isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND);
        }
        return get(id);
    }

    @Transactional
    public void delete(String id) {
        lock(id);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM patrol_plan WHERE route_id=?)
                    OR EXISTS(SELECT 1 FROM patrol_task WHERE route_id=?)
                    OR EXISTS(SELECT 1 FROM patrol_record WHERE route_id=?)
                """, Boolean.class, id, id, id))) {
            throw new ResponseStatusException(CONFLICT);
        }
        jdbc.update("DELETE FROM patrol_route_point WHERE route_id=?", id);
        jdbc.update("DELETE FROM patrol_route WHERE route_id=?", id);
    }
}
