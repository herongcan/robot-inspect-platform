package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.command.application.CommandDispatcher;
import com.robot.inspect.command.application.DefaultRobotDispatchStrategy;
import com.robot.inspect.patrol.application.PatrolDispatchRepository;
import com.robot.inspect.patrol.application.PatrolDispatch;
import com.robot.inspect.patrol.application.PatrolTasks;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PatrolDispatchTest {
    private static final String TASK = "task-1";
    private static final String ROUTE = "route-1";
    private static final String MAP = "map-1";
    private static final String DEVICE = "rb-" + "a".repeat(32);
    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");

    @Test
    void assignmentKeepsOccupationTaskAndOutboxCallOrderInOneTransactionalMethod() throws Exception {
        var repository = mock(PatrolDispatchRepository.class);
        var tasks = mock(PatrolTasks.class);
        var commands = mock(CommandDispatcher.class);
        var json = new ObjectMapper();
        var clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var strategy = new DefaultRobotDispatchStrategy(.35, .25, .25, .15);
        JsonNode snapshot = json.readTree("{\"x\":1,\"y\":2,\"pointType\":\"GENERAL\"}");
        var task = new PatrolTasks.Task(TASK, "Morning", "plan-1", ROUTE, 5, "PENDING", NOW, 1,
                List.of(new PatrolTasks.Point("point-1", 1, "PENDING", snapshot)));
        when(repository.lockAssignment(TASK)).thenReturn(true);
        when(tasks.task(TASK)).thenReturn(task);
        when(repository.routeMapId(ROUTE)).thenReturn(MAP);
        when(repository.idleDeviceIds(MAP, 20)).thenReturn(List.of(DEVICE));
        when(repository.lockEligibleBattery(DEVICE, MAP, 20, NOW.minusSeconds(30).toEpochMilli(), NOW.toEpochMilli()))
                .thenReturn(Optional.of(80.0));
        when(repository.hasOccupancy(DEVICE)).thenReturn(false);
        when(repository.capabilities(DEVICE)).thenReturn(List.of());
        when(repository.lastPosition(DEVICE)).thenReturn(Optional.empty());
        when(repository.recentTaskCount(DEVICE)).thenReturn(0L);
        when(repository.markDispatching(TASK, DEVICE, 1)).thenReturn(true);
        var dispatch = new PatrolDispatch(repository, tasks, commands, json, clock, strategy, 30, 20);

        assertTrue(dispatch.assign(TASK, null).isPresent());

        var order = inOrder(repository, commands);
        order.verify(repository).lockAssignment(TASK);
        order.verify(repository).routeMapId(ROUTE);
        order.verify(repository).idleDeviceIds(MAP, 20);
        order.verify(repository).lockEligibleBattery(DEVICE, MAP, 20,
                NOW.minusSeconds(30).toEpochMilli(), NOW.toEpochMilli());
        order.verify(repository).hasOccupancy(DEVICE);
        order.verify(repository).capabilities(DEVICE);
        order.verify(repository).lastPosition(DEVICE);
        order.verify(repository).recentTaskCount(DEVICE);
        order.verify(repository).insertOccupancy(DEVICE, TASK);
        order.verify(repository).markDispatching(TASK, DEVICE, 1);
        order.verify(commands).enqueue(eq(DEVICE), eq(TASK), eq("PATROL"), any(), eq("system-dispatch"),
                anyString(), eq(NOW.plusSeconds(180)), eq(NOW));
        assertTrue(PatrolDispatch.class.getMethod("assign", String.class, Integer.class)
                .isAnnotationPresent(Transactional.class));
    }
}
