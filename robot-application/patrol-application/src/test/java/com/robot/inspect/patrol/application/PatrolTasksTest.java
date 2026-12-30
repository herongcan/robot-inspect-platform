package com.robot.inspect.patrol.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PatrolTasksTest {
    private static final Instant BASE = Instant.parse("2026-12-27T01:00:00.123456Z");

    @Test
    void duplicateTriggerAtSameMillisecondReturnsExistingTaskWithoutCreatingAgain() {
        var repository = mock(PatrolTaskRepository.class);
        var routes = mock(PatrolRoutes.class);
        var resources = mock(PatrolResources.class);
        var json = new ObjectMapper();
        var clock = Clock.fixed(BASE, ZoneOffset.UTC);
        when(repository.findPlan("plan-1", true)).thenReturn(Optional.of(new PatrolTaskRepository.PlanRow(
                "Morning", "route-1", "0 * * * * *", true, 5, 2, BASE)));
        when(repository.taskIdsForPlanAt("plan-1", BASE.truncatedTo(java.time.temporal.ChronoUnit.MILLIS)))
                .thenReturn(List.of("task-1"));
        when(repository.taskPoints("task-1")).thenReturn(List.of());
        when(repository.findTask("task-1")).thenReturn(Optional.of(new PatrolTaskRepository.TaskRow(
                "Morning", "plan-1", "route-1", 5, "PENDING",
                BASE.truncatedTo(java.time.temporal.ChronoUnit.MILLIS), 2)));
        var tasks = new PatrolTasks(repository, routes, resources, json, clock);

        var result = tasks.trigger("plan-1", BASE);

        assertEquals("task-1", result.taskId());
        verify(repository, never()).insertTask(anyString(), anyString(), anyString(), anyString(),
                anyInt(), any(), anyBoolean());
        verifyNoInteractions(routes, resources);
    }

    @Test
    void taskCountDelegatesToRepository() {
        var repository = mock(PatrolTaskRepository.class);
        when(repository.countTasksByStatus("COMPLETED")).thenReturn(4L);
        var tasks = new PatrolTasks(repository, mock(PatrolRoutes.class), mock(PatrolResources.class),
                new ObjectMapper(), Clock.fixed(BASE, ZoneOffset.UTC));
        assertEquals(4L, tasks.taskCount("COMPLETED"));
    }
}
