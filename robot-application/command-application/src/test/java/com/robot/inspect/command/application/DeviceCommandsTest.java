package com.robot.inspect.command.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DeviceCommandsTest {
    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");

    @Test
    void createRejectsExpiredRequestBeforePersisting() throws Exception {
        var repository = mock(CommandRepository.class);
        when(repository.lockActor("user-1")).thenReturn(true);
        when(repository.findByActorAndKey("user-1", "key-1")).thenReturn(Optional.empty());
        var commands = new DeviceCommands(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), 30, 3);
        var body = new ObjectMapper().readTree("""
                {"commandType":"PING","payload":{},"expiresAt":"2026-12-27T00:59:59Z"}
                """);
        var failure = assertThrows(ResponseStatusException.class,
                () -> commands.create("rb-" + "a".repeat(32), "user-1", "key-1", body));
        assertEquals(HttpStatus.BAD_REQUEST, failure.getStatusCode());
        verify(repository).lockActor("user-1");
        verify(repository).findByActorAndKey("user-1", "key-1");
        verify(repository, never()).insertCommand(anyString(), anyString(), anyString(), anyString(), anyString());
        verify(repository, never()).insertOutbox(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    void createRejectsTaskAssignedToAnotherDevice() throws Exception {
        var repository = mock(CommandRepository.class);
        var body = new ObjectMapper().readTree("""
                {"commandType":"PING","taskId":"task-1","payload":{},"expiresAt":"2026-12-27T01:10:00Z"}
                """);
        when(repository.lockActor("user-1")).thenReturn(true);
        when(repository.findByActorAndKey("user-1", "key-1")).thenReturn(Optional.empty());
        when(repository.lockTaskDevice("task-1")).thenReturn(Optional.of("rb-" + "b".repeat(32)));
        var commands = new DeviceCommands(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), 30, 3);
        var failure = assertThrows(ResponseStatusException.class,
                () -> commands.create("rb-" + "a".repeat(32), "user-1", "key-1", body));
        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        verify(repository, never()).insertCommand(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void timeoutCountSeparatesPubackAndDeviceAckStages() {
        var repository = mock(CommandRepository.class);
        when(repository.countTimeouts(false)).thenReturn(2L);
        when(repository.countTimeouts(true)).thenReturn(1L);
        var commands = new DeviceCommands(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), 30, 3);
        assertEquals(2L, commands.timeoutCount(false));
        assertEquals(1L, commands.timeoutCount(true));
    }

    @Test
    void enqueueWritesCommandAndOutboxTogether() throws Exception {
        var repository = mock(CommandRepository.class);
        var body = new ObjectMapper().readTree("{\"payload\":{}}");
        when(repository.findCommand(anyString())).thenReturn(Optional.of(new CommandRepository.StoredCommand(
                "command-1", "device-1", "task-1", "PATROL", body.path("payload"), "CREATED",
                NOW.plusSeconds(180), 0, 0)));
        var commands = new DeviceCommands(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC), 30, 3);
        commands.enqueue("device-1", "task-1", "PATROL", body, "system-dispatch", "key-1",
                NOW.plusSeconds(180), NOW);
        verify(repository).insertCommand(anyString(), eq("device-1"), eq("task-1"), eq("PATROL"), anyString());
        verify(repository).insertOutbox(anyString(), eq("system-dispatch"), eq("key-1"),
                eq(NOW.plusSeconds(180)), eq(NOW));
    }
}
