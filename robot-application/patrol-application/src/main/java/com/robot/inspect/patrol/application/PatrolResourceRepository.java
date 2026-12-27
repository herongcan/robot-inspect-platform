package com.robot.inspect.patrol.application;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface PatrolResourceRepository {
    Optional<Map<String, Object>> find(PatrolResourceKind kind, String parent, String id);

    long count(PatrolResourceKind kind, String parent);

    List<Map<String, Object>> list(PatrolResourceKind kind, String parent, int limit, long offset);

    void insert(PatrolResourceKind kind, Map<String, Object> values);

    int update(PatrolResourceKind kind, String id, Map<String, Object> values);

    boolean lock(PatrolResourceKind kind, String id);

    boolean lockArea(String areaId, String mapId);

    int setEnabled(PatrolResourceKind kind, String id, boolean enabled);

    boolean hasReferences(PatrolResourceKind kind, String id);

    int delete(PatrolResourceKind kind, String id);
}
