package com.robot.inspect.command.application;

import com.robot.inspect.common.mq.CommandFeedback;

import java.time.Instant;

public interface CommandOutcomeRepository {
    record CommandRow(String taskId, String commandType, String brokerAckAt, String deviceAckAt, String executionResult) {}
    record CommandSnapshot(String commandId, String deviceId, String taskId, String commandType,
                           String commandStatus, Instant expiresAt, int retryCount, int version) {}

    boolean recordBrokerAck(String commandId, int version, Instant now);

    void extendLease(String commandId, Instant leaseUntil);

    boolean lockFeedbackCommand(CommandFeedback event, Instant now);

    void recordDeviceAck(String commandId, Instant now);

    void recordExecutionResult(String commandId, String resultJson);

    CommandRow loadCommand(String commandId);

    void markAcked(String commandId);

    void markCompleted(String commandId, String status, Instant now);

    java.util.List<String> pointIds(String taskId);

    void completePoint(String taskId, String pointId, String resultJson, Instant now);

    void advanceTask(String taskId, String from, String to, Instant now);

    void deleteOccupancy(String taskId);

    boolean reconcile(String commandId);
}
