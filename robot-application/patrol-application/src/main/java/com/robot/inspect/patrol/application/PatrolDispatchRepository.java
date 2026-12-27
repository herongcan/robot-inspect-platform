package com.robot.inspect.patrol.application;

import java.util.List;
import java.util.Optional;

public interface PatrolDispatchRepository {
    record Position(double x, double y) {}

    boolean lockAssignment(String taskId);

    String routeMapId(String routeId);

    List<String> idleDeviceIds(String mapId, int minimumBattery);

    Optional<Double> lockEligibleBattery(String deviceId, String mapId, int minimumBattery,
                                         long heartbeatAfter, long now);

    boolean hasOccupancy(String deviceId);

    List<String> capabilities(String deviceId);

    Optional<Position> lastPosition(String deviceId);

    long recentTaskCount(String deviceId);

    void insertOccupancy(String deviceId, String taskId);

    boolean markDispatching(String taskId, String deviceId, int version);

    List<String> pendingTaskIds();
}
