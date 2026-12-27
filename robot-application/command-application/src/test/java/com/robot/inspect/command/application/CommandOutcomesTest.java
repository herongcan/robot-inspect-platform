package com.robot.inspect.command.application;

import com.robot.inspect.common.mq.CommandFeedback;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CommandOutcomesTest {
    private static final Instant NOW = Instant.parse("2026-12-27T01:00:00Z");

    @Test
    void earlyFeedbackDoesNotAdvanceBeforeBrokerAck() {
        var repository = mock(CommandOutcomeRepository.class);
        var outcomes = new CommandOutcomes(repository, new com.fasterxml.jackson.databind.ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        outcomes.feedback(new CommandFeedback("command-1", "device-1", 1, "ACK", Map.of()));
        verify(repository, never()).recordDeviceAck(anyString(), any());
        verify(repository, never()).reconcile(anyString());
    }

    @Test
    void brokerAckRecordsLeaseAndReconciles() {
        var repository = mock(CommandOutcomeRepository.class);
        when(repository.recordBrokerAck("command-1", 1, NOW)).thenReturn(true);
        when(repository.loadCommand("command-1")).thenReturn(new CommandOutcomeRepository.CommandRow(
                null, "PING", NOW.toString(), NOW.toString(), null));
        var outcomes = new CommandOutcomes(repository, new com.fasterxml.jackson.databind.ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
        var command = new DeviceCommands.Command("command-1", "device-1", null, "PING",
                null, "SENDING", NOW.plusSeconds(60), 0, 1);
        outcomes.brokerAck(command, 15);
        verify(repository).extendLease(eq("command-1"), any());
        verify(repository).reconcile("command-1");
    }
}
