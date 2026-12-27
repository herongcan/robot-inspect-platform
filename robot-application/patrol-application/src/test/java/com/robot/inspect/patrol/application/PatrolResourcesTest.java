package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class PatrolResourcesTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void savePointRejectsAreaOutsideMapBeforeWrite() throws Exception {
        var repository = new FakeRepository();
        repository.lockResult = true;
        repository.areaFound = false;
        var resources = new PatrolResources(repository);
        var body = json.readTree("""
                {"mapId":"map-1","areaId":"area-1","pointName":"Door","x":1,"y":2,"pointType":"GENERAL"}
                """);

        var failure = assertThrows(ResponseStatusException.class,
                () -> resources.save(PatrolResourceKind.POINT, null, null, body));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, failure.getStatusCode());
        assertFalse(repository.inserted);
    }

    @Test
    void deleteReferencedMapReturnsConflictWithoutDeleting() {
        var repository = new FakeRepository();
        repository.lockResult = true;
        repository.row = Optional.of(Map.of("id", 1, "map_id", "map-1", "map_name", "Inspection"));
        repository.referenced = true;
        var resources = new PatrolResources(repository);

        var failure = assertThrows(ResponseStatusException.class,
                () -> resources.delete(PatrolResourceKind.MAP, null, "map-1"));

        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        assertFalse(repository.deleted);
    }

    @Test
    void projectionUsesCamelCaseAndExcludesInternalId() {
        var repository = new FakeRepository();
        repository.row = Optional.of(new java.util.LinkedHashMap<>(Map.of(
                "id", 1, "map_id", "map-1", "map_name", "Inspection")));
        var resources = new PatrolResources(repository);

        var result = resources.get(PatrolResourceKind.MAP, null, "map-1");

        assertFalse(result.containsKey("id"));
        assertEquals("map-1", result.get("mapId"));
        assertEquals("Inspection", result.get("mapName"));
    }

    private static final class FakeRepository implements PatrolResourceRepository {
        Optional<Map<String, Object>> row = Optional.empty();
        boolean lockResult;
        boolean areaFound;
        boolean inserted;
        boolean referenced;
        boolean deleted;

        @Override
        public Optional<Map<String, Object>> find(PatrolResourceKind kind, String parent, String id) {
            return row;
        }

        @Override
        public long count(PatrolResourceKind kind, String parent) {
            return row.isPresent() ? 1 : 0;
        }

        @Override
        public List<Map<String, Object>> list(PatrolResourceKind kind, String parent, int limit, long offset) {
            return row.map(List::of).orElse(List.of());
        }

        @Override
        public void insert(PatrolResourceKind kind, Map<String, Object> values) {
            inserted = true;
        }

        @Override
        public int update(PatrolResourceKind kind, String id, Map<String, Object> values) {
            return 1;
        }

        @Override
        public boolean lock(PatrolResourceKind kind, String id) {
            return lockResult;
        }

        @Override
        public boolean lockArea(String areaId, String mapId) {
            return areaFound;
        }

        @Override
        public int setEnabled(PatrolResourceKind kind, String id, boolean enabled) {
            return 1;
        }

        @Override
        public boolean hasReferences(PatrolResourceKind kind, String id) {
            return referenced;
        }

        @Override
        public int delete(PatrolResourceKind kind, String id) {
            deleted = true;
            return 1;
        }
    }
}
