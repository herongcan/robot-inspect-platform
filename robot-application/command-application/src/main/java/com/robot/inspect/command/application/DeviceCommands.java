package com.robot.inspect.command.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static org.springframework.http.HttpStatus.*;

@Service
public class DeviceCommands implements CommandDispatcher {
    public record Command(String commandId, String deviceId, String taskId, String commandType,
                          JsonNode payload, String commandStatus, Instant expiresAt, int retryCount, int version) {}

    private final CommandRepository repository;
    private final ObjectMapper json;
    private final Clock clock;
    private final int leaseSeconds;
    private final int maxRetries;

    public DeviceCommands(CommandRepository repository, ObjectMapper json, Clock clock,
                          @org.springframework.beans.factory.annotation.Value("${robot.command.lease-seconds:30}") int leaseSeconds,
                          @org.springframework.beans.factory.annotation.Value("${robot.command.max-retries:3}") int maxRetries) {
        if (leaseSeconds < 1 || maxRetries < 0) {
            throw new IllegalArgumentException("Invalid command lease or retry count");
        }
        this.repository = repository;
        this.json = json;
        this.clock = clock;
        this.leaseSeconds = leaseSeconds;
        this.maxRetries = maxRetries;
    }

    @Transactional
    public Command create(String device, String actor, String key, JsonNode body) {
        if (key == null || !key.matches("[!-~]{1,128}") || !body.isObject()) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        String type = required(body, "commandType", 32);
        if (!type.matches("[A-Z][A-Z0-9_]*") || "PATROL".equals(type)) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        String task = body.hasNonNull("taskId") ? required(body, "taskId", 64) : null;
        JsonNode payload = body.path("payload");
        if (!payload.isObject() || payload.toString().length() > 32_768) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        Instant expires = Instant.parse(required(body, "expiresAt", 40)).truncatedTo(ChronoUnit.MILLIS);
        if (!repository.lockActor(actor)) {
            throw new ResponseStatusException(UNAUTHORIZED);
        }
        var existing = repository.findByActorAndKey(actor, key);
        if (existing.isPresent()) {
            var prior = existing.get();
            if (!device.equals(prior.deviceId()) || !Objects.equals(task, prior.taskId())
                    || !type.equals(prior.commandType()) || !payload.equals(prior.payload())
                    || !expires.equals(prior.expiresAt())) {
                throw new ResponseStatusException(CONFLICT);
            }
            return convert(prior);
        }
        Instant now = clock.instant();
        if (!expires.isAfter(now) || expires.isAfter(now.plus(1, ChronoUnit.DAYS))) {
            throw new ResponseStatusException(BAD_REQUEST);
        }
        if (task != null) {
            var assigned = repository.lockTaskDevice(task);
            if (assigned.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
            if (!device.equals(assigned.get())) throw new ResponseStatusException(CONFLICT);
        }
        var active = repository.lockDeviceActive(device);
        if (active.isEmpty()) throw new ResponseStatusException(NOT_FOUND);
        if (!active.get()) throw new ResponseStatusException(CONFLICT);
        return enqueue(device, task, type, payload, actor, key, expires, now);
    }

    @Override
    public Command enqueue(String device, String task, String type, JsonNode payload,
                           String actor, String key, Instant expires, Instant now) {
        String id = UUID.randomUUID().toString();
        repository.insertCommand(id, device, task, type, payload.toString());
        repository.insertOutbox(id, actor, key, expires, now);
        return get(id);
    }

    @Transactional
    public Optional<Command> claim() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        repository.expireAndTimeout(now, maxRetries);
        var due = repository.lockDueCommandIds(now, maxRetries);
        if (due.isEmpty()) return Optional.empty();
        String id = due.getFirst();
        repository.markSending(id, now, now.plusSeconds(leaseSeconds));
        return Optional.of(get(id));
    }

    public boolean canPublish(Command claim) {
        return canPublish(claim.commandId(), claim.version(), claim.deviceId());
    }

    public boolean canPublish(String id, int version, String deviceId) {
        return repository.canPublish(id, version, deviceId, clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }

    public Command get(String id) {
        return repository.findCommand(id).map(this::convert)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND));
    }

    public long timeoutCount(boolean brokerAckPresent) {
        return repository.countTimeouts(brokerAckPresent);
    }

    public PageResult<Command> list(PageRequest page) {
        return new PageResult<>(repository.countCommands(), repository.listCommands(page.pageSize(), page.offset())
                .stream().map(this::convert).toList());
    }

    public Optional<String> protocolType(String deviceId) {
        return repository.protocolType(deviceId);
    }

    private Command convert(CommandRepository.StoredCommand row) {
        return new Command(row.commandId(), row.deviceId(), row.taskId(), row.commandType(), row.payload(),
                row.commandStatus(), row.expiresAt(), row.retryCount(), row.version());
    }

    private static String required(JsonNode body, String field, int max) {
        JsonNode node = body.path(field);
        if (node.isMissingNode() || node.isNull()) throw new ResponseStatusException(BAD_REQUEST);
        String value = node.textValue();
        if (value == null || value.isBlank() || value.length() > max) throw new ResponseStatusException(BAD_REQUEST);
        return value;
    }
}
