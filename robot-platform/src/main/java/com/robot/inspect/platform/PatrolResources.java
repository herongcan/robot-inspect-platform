package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
class PatrolResources {
    enum Kind {
        MAP("robot_map", "map_id"), AREA("robot_area", "area_id"), POINT("robot_point", "point_id");
        final String table;
        final String key;

        Kind(String table, String key) {
            this.table = table;
            this.key = key;
        }
    }

    private final JdbcTemplate jdbc;

    PatrolResources(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Map<String, Object> get(Kind kind, String parent, String id) {
        return jdbc.query("SELECT * FROM " + kind.table + " WHERE " + kind.key + "=?"
                        + (parent == null ? "" : " AND map_id=?"), PatrolResources::project,
                parent == null ? new Object[]{id} : new Object[]{id, parent}).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    PageResult<Map<String, Object>> list(Kind kind, String parent, PageRequest page) {
        String where = parent == null ? "" : " WHERE map_id=?";
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + kind.table + where, Long.class,
                parent == null ? new Object[]{} : new Object[]{parent});
        return new PageResult<>(total, jdbc.query("SELECT * FROM " + kind.table + where + " ORDER BY id LIMIT ? OFFSET ?",
                PatrolResources::project, parent == null ? new Object[]{page.pageSize(), page.offset()}
                        : new Object[]{parent, page.pageSize(), page.offset()}));
    }

    @Transactional
    public Map<String, Object> save(Kind kind, String parent, String id, JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        var values = new LinkedHashMap<String, Object>();
        switch (kind) {
            case MAP -> {
                values.put("map_name", required(body, "mapName", 128));
                values.put("map_code", required(body, "mapCode", 64));
                values.put("map_url", optional(body, "mapUrl", 2048));
                values.put("resolution", decimal(body, "resolution", false));
                values.put("origin_x", decimal(body, "originX", false));
                values.put("origin_y", decimal(body, "originY", false));
                values.put("width", dimension(body, "width"));
                values.put("height", dimension(body, "height"));
            }
            case AREA -> {
                lock(Kind.MAP, parent);
                values.put("map_id", parent);
                values.put("area_name", required(body, "areaName", 128));
                values.put("area_desc", optional(body, "areaDesc", 4096));
            }
            case POINT -> {
                String mapId = required(body, "mapId", 64);
                lock(Kind.MAP, mapId);
                String areaId = optional(body, "areaId", 64);
                if (areaId != null && jdbc.queryForList("""
                        SELECT id FROM robot_area WHERE area_id=? AND map_id=? FOR UPDATE
                        """, areaId, mapId).isEmpty()) {
                    throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
                }
                values.put("map_id", mapId);
                values.put("area_id", areaId);
                values.put("point_name", required(body, "pointName", 128));
                values.put("x", decimal(body, "x", true));
                values.put("y", decimal(body, "y", true));
                values.put("theta", decimal(body, "theta", false));
                String type = required(body, "pointType", 32);
                if (!List.of("TEMPERATURE", "CAMERA", "METER", "GAS", "GENERAL").contains(type)) {
                    throw new ResponseStatusException(BAD_REQUEST);
                }
                values.put("point_type", type);
                var config = body.get("detectionConfig");
                values.put("detection_config", config == null || config.isNull() ? null : config.toString());
            }
        }
        if (id == null) {
            id = UUID.randomUUID().toString();
            values.put(kind.key, id);
            if (kind == Kind.POINT) {
                values.put("enabled", true);
            } else {
                values.put("status", "ENABLED");
            }
            jdbc.update("INSERT INTO " + kind.table + "(" + String.join(",", values.keySet())
                    + ") VALUES (" + String.join(",", java.util.Collections.nCopies(values.size(), "?")) + ")",
                    values.values().toArray());
        } else {
            lock(kind, id);
            var old = get(kind, parent, id);
            if (kind == Kind.POINT && !old.get("mapId").equals(values.get("map_id"))) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            }
            var args = new java.util.ArrayList<>(values.values());
            args.add(id);
            jdbc.update("UPDATE " + kind.table + " SET " + String.join(",", values.keySet().stream()
                    .map(column -> column + "=?").toList()) + " WHERE " + kind.key + "=?", args.toArray());
        }
        return get(kind, parent, id);
    }

    @Transactional
    public Map<String, Object> setEnabled(Kind kind, String parent, String id, boolean enabled) {
        lock(kind, id);
        get(kind, parent, id);
        if (kind == Kind.POINT) {
            jdbc.update("UPDATE robot_point SET enabled=? WHERE point_id=?", enabled, id);
        } else {
            jdbc.update("UPDATE " + kind.table + " SET status=? WHERE " + kind.key + "=?",
                    enabled ? "ENABLED" : "DISABLED", id);
        }
        return get(kind, parent, id);
    }

    @Transactional
    public void delete(Kind kind, String parent, String id) {
        lock(kind, id);
        get(kind, parent, id);
        var references = switch (kind) {
            case MAP -> List.of("robot_area", "robot_point", "patrol_route", "robot_device");
            case AREA -> List.of("robot_point");
            case POINT -> List.of("patrol_route_point", "patrol_task_point", "patrol_record");
        };
        if (references.stream().anyMatch(table -> exists(table, kind.key + "=?", id))) {
            throw new ResponseStatusException(CONFLICT);
        }
        jdbc.update("DELETE FROM " + kind.table + " WHERE " + kind.key + "=?", id);
    }

    void lock(Kind kind, String id) {
        if (jdbc.queryForList("SELECT id FROM " + kind.table + " WHERE " + kind.key + "=? FOR UPDATE", id).isEmpty()) {
            throw new ResponseStatusException(NOT_FOUND);
        }
    }

    private boolean exists(String table, String where, Object... args) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM " + table + " WHERE " + where + ")",
                Boolean.class, args));
    }

    private static Map<String, Object> project(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        var result = new LinkedHashMap<String, Object>();
        for (int column = 2; column <= row.getMetaData().getColumnCount(); column++) {
            String[] words = row.getMetaData().getColumnLabel(column).split("_");
            var key = new StringBuilder(words[0]);
            for (int word = 1; word < words.length; word++) {
                key.append(Character.toUpperCase(words[word].charAt(0))).append(words[word].substring(1));
            }
            result.put(key.toString(), row.getObject(column));
        }
        return result;
    }

    static String required(JsonNode body, String field, int max) {
        String value = optional(body, field, max);
        if (value == null) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return value;
    }

    private static String optional(JsonNode body, String field, int max) {
        JsonNode item = body.path(field);
        if (item.isMissingNode() || item.isNull()) {
            return null;
        }
        String value = item.textValue();
        if (value == null || value.isBlank() || value.length() > max) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return value;
    }

    private static BigDecimal decimal(JsonNode body, String field, boolean required) {
        JsonNode item = body.path(field);
        if (!required && (item.isMissingNode() || item.isNull())) {
            return null;
        }
        if (!item.isNumber() || item.decimalValue().abs().compareTo(new BigDecimal("10000000000")) >= 0
                || item.decimalValue().stripTrailingZeros().scale() > 6) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return item.decimalValue();
    }

    private static Integer dimension(JsonNode body, String field) {
        JsonNode item = body.path(field);
        if (item.isMissingNode() || item.isNull()) {
            return null;
        }
        if (!item.isIntegralNumber() || !item.canConvertToInt() || item.intValue() < 1) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        return item.intValue();
    }
}
