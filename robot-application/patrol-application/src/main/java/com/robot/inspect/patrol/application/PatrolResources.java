package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class PatrolResources {
    private final PatrolResourceRepository repository;

    public PatrolResources(PatrolResourceRepository repository) {
        this.repository = repository;
    }

    public Map<String, Object> get(PatrolResourceKind kind, String parent, String id) {
        return repository.find(kind, parent, id).map(this::project).orElseThrow(
                () -> new ResponseStatusException(NOT_FOUND));
    }

    public PageResult<Map<String, Object>> list(PatrolResourceKind kind, String parent, PageRequest page) {
        long total = repository.count(kind, parent);
        return new PageResult<>(total, repository.list(kind, parent, page.pageSize(), page.offset()).stream()
                .map(this::project).toList());
    }

    @Transactional
    public Map<String, Object> save(PatrolResourceKind kind, String parent, String id, JsonNode body) {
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
                lock(PatrolResourceKind.MAP, parent);
                values.put("map_id", parent);
                values.put("area_name", required(body, "areaName", 128));
                values.put("area_desc", optional(body, "areaDesc", 4096));
            }
            case POINT -> {
                String mapId = required(body, "mapId", 64);
                lock(PatrolResourceKind.MAP, mapId);
                String areaId = optional(body, "areaId", 64);
                if (areaId != null && !repository.lockArea(areaId, mapId)) {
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
            values.put(idColumn(kind), id);
            if (kind == PatrolResourceKind.POINT) {
                values.put("enabled", true);
            } else {
                values.put("status", "ENABLED");
            }
            repository.insert(kind, values);
        } else {
            lock(kind, id);
            var old = get(kind, parent, id);
            if (kind == PatrolResourceKind.POINT && !Objects.equals(old.get("mapId"), values.get("map_id"))) {
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
            }
            repository.update(kind, id, values);
        }
        return get(kind, parent, id);
    }

    @Transactional
    public Map<String, Object> setEnabled(PatrolResourceKind kind, String parent, String id, boolean enabled) {
        lock(kind, id);
        get(kind, parent, id);
        repository.setEnabled(kind, id, enabled);
        return get(kind, parent, id);
    }

    @Transactional
    public void delete(PatrolResourceKind kind, String parent, String id) {
        lock(kind, id);
        get(kind, parent, id);
        if (repository.hasReferences(kind, id)) {
            throw new ResponseStatusException(CONFLICT);
        }
        repository.delete(kind, id);
    }

    public void lock(PatrolResourceKind kind, String id) {
        if (!repository.lock(kind, id)) {
            throw new ResponseStatusException(NOT_FOUND);
        }
    }

    public static String required(JsonNode body, String field, int max) {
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

    private static String idColumn(PatrolResourceKind kind) {
        return switch (kind) {
            case MAP -> "map_id";
            case AREA -> "area_id";
            case POINT -> "point_id";
        };
    }

    private Map<String, Object> project(Map<String, Object> row) {
        var result = new LinkedHashMap<String, Object>();
        row.forEach((column, value) -> {
            if ("id".equalsIgnoreCase(column)) {
                return;
            }
            String[] words = column.toLowerCase(Locale.ROOT).split("_");
            var key = new StringBuilder(words[0]);
            for (int index = 1; index < words.length; index++) {
                if (!words[index].isEmpty()) {
                    key.append(Character.toUpperCase(words[index].charAt(0))).append(words[index].substring(1));
                }
            }
            result.put(key.toString(), value);
        });
        return result;
    }
}
