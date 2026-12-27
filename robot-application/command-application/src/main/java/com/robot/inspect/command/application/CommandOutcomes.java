package com.robot.inspect.command.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.mq.CommandFeedback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

@Service
public class CommandOutcomes {
    private final CommandOutcomeRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    public CommandOutcomes(CommandOutcomeRepository repository, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public void brokerAck(DeviceCommands.Command claim, long ackSeconds) {
        var now = clock.instant();
        if (!repository.recordBrokerAck(claim.commandId(), claim.version(), now)) return;
        repository.extendLease(claim.commandId(),
                now.plusSeconds(ackSeconds + (1L << Math.min(10, claim.retryCount()))));
        if ("PATROL".equals(claim.commandType())) {
            repository.advanceTask(claim.taskId(), "DISPATCHING", "DISPATCHED", now);
        }
        reconcile(claim.commandId());
    }

    @Transactional
    public void feedback(CommandFeedback event) {
        if (!"ACK".equals(event.type()) && !"RESULT".equals(event.type())) return;
        var now = clock.instant();
        if (!repository.lockFeedbackCommand(event, now)) return;
        if ("ACK".equals(event.type())) {
            repository.recordDeviceAck(event.commandId(), now);
        } else {
            if (event.result() == null || !(event.result().get("success") instanceof Boolean)) return;
            repository.recordExecutionResult(event.commandId(), json.valueToTree(event.result()).toString());
        }
        reconcile(event.commandId());
    }

    private void reconcile(String id) {
        var row = repository.loadCommand(id);
        if (row == null) return;
        if (row.brokerAckAt() == null || row.deviceAckAt() == null) return;
        repository.reconcile(id);
        repository.markAcked(id);
        String task = "PATROL".equals(row.commandType()) ? row.taskId() : null;
        var now = clock.instant();
        if (task != null) repository.advanceTask(task, "DISPATCHED", "ACCEPTED", now);
        if (row.executionResult() == null) return;
        var result = parse(row.executionResult());
        boolean success = result.path("success").asBoolean();
        if (task != null && success) {
            var points = repository.pointIds(task);
            var actual = new java.util.ArrayList<String>();
            result.path("points").forEach(point -> actual.add(point.path("pointId").asText()));
            if (points.isEmpty() || !points.equals(actual)) {
                success = false;
            } else {
                repository.advanceTask(task, "ACCEPTED", "RUNNING", now);
                for (var point : result.path("points")) {
                    repository.completePoint(task, point.path("pointId").asText(), point.toString(), now);
                }
                repository.advanceTask(task, "RUNNING", "COMPLETED", now);
            }
        }
        if (task != null) {
            if (!success) repository.advanceTask(task, "ACCEPTED", "FAILED", now);
            repository.deleteOccupancy(task);
        }
        repository.markCompleted(id, success ? "SUCCESS" : "FAILED", now);
    }

    private JsonNode parse(String source) {
        try {
            return json.readTree(source);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("Invalid result", failure);
        }
    }
}
