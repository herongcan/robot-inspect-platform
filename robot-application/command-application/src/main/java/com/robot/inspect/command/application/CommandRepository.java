package com.robot.inspect.command.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface CommandRepository {
    record StoredCommand(String commandId, String deviceId, String taskId, String commandType,
                         JsonNode payload, String commandStatus, Instant expiresAt, int retryCount, int version) {}

    boolean lockActor(String actor);

    Optional<StoredCommand> findByActorAndKey(String actor, String key);

    Optional<String> lockTaskDevice(String taskId);

    Optional<Boolean> lockDeviceActive(String deviceId);

    void insertCommand(String commandId, String deviceId, String taskId, String commandType, String payloadJson);

    void insertOutbox(String commandId, String actor, String key, Instant expiresAt, Instant availableAt);

    void expireAndTimeout(Instant now, int maxRetries);

    List<String> lockDueCommandIds(Instant now, int maxRetries);

    void markSending(String commandId, Instant now, Instant leaseUntil);

    void extendLease(String commandId, Instant leaseUntil);

    boolean canPublish(String commandId, int version, String deviceId, Instant now);

    Optional<StoredCommand> findCommand(String commandId);

    long countCommands();

    long countTimeouts(boolean brokerAckPresent);

    List<StoredCommand> listCommands(int limit, long offset);

    Optional<String> protocolType(String deviceId);
}
