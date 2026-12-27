package com.robot.inspect.patrol.application;

import java.util.List;
import java.util.Optional;

public interface PatrolRouteRepository {
    record RouteRow(String mapId, String routeName, String status) {}

    List<String> pointIds(String routeId);

    Optional<RouteRow> find(String routeId);

    long count();

    List<String> listIds(int limit, long offset);

    void insert(String id, String mapId, String name);

    void insertPoints(String routeId, List<String> pointIds);

    boolean lockRoute(String routeId);

    boolean lockEnabledPoint(String mapId, String pointId);

    boolean hasReferences(String routeId);

    void deletePoints(String routeId);

    void delete(String routeId);
}
