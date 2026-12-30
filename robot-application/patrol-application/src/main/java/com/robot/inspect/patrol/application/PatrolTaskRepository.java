package com.robot.inspect.patrol.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PatrolTaskRepository {
    record PlanRow(String planName, String routeId, String cronExpression, boolean enabled,
                   int priority, int version, Instant nextFireAt) {}

    record TaskRow(String taskName, String planId, String routeId, int priority,
                   String taskStatus, Instant scheduledTime, int version) {}

    record PointRow(String pointId, int sequence, String executionStatus, String snapshotJson) {}

    record TaskStateRow(String status, int version, boolean skipAllowed) {}

    record PointSnapshot(String pointId, int sequence, String snapshotJson) {}

    Optional<PlanRow> findPlan(String planId, boolean lock);

    long countPlans();

    List<String> listPlanIds(int limit, long offset);

    void insertPlan(String id, String name, String routeId, String cron, int priority, Instant nextFireAt);

    int updatePlan(String id, String name, String routeId, String cron, int priority, Instant nextFireAt);

    int enablePlan(String id, boolean enabled, Instant nextFireAt);

    void deletePlan(String id);

    boolean hasTasksForPlan(String planId);

    List<String> duePlanIds(Instant now);

    void updateNextFireAt(String planId, Instant nextFireAt);

    List<String> taskIdsForPlanAt(String planId, Instant scheduledTime);

    long countTasks();

    long countTasksByStatus(String status);

    List<String> listTaskIds(int limit, long offset);

    Optional<TaskRow> findTask(String taskId);

    List<PointRow> taskPoints(String taskId);

    Optional<TaskStateRow> lockTask(String taskId);

    boolean allPointsComplete(String taskId);

    void updateTaskStatus(String taskId, String target, Instant now);

    void bumpTaskVersion(String taskId);

    Optional<String> pointStatus(String taskId, String pointId);

    void updatePointStatus(String taskId, String pointId, String target, Instant now);

    void insertTask(String id, String name, String planId, String routeId, int priority,
                    Instant scheduledTime, boolean allowSkip);

    void insertTaskPoints(String taskId, List<PointSnapshot> points);
}
