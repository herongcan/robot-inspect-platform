package com.robot.inspect.device;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class DeviceStatus {
    public record View(String deviceId, String onlineStatus, String runningStatus) {}
    public record AccessChanging(String deviceId) {}

    record Snapshot(int generation, HeartbeatWatermark heartbeat) {
        boolean online(int current, Instant now, Duration timeout) {
            return generation == current && heartbeat.online(now, timeout);
        }
    }

    public record State(int generation, long revision, long sequence, long received, Integer battery) {}
    public record Availability(long online, long offline) {}
    public interface Cache {
        Optional<State> get(String id);
        void put(String id, State state, long deadline);
    }

    private record Gate(int generation, long revision, String running, boolean active) {}

    private final DeviceStatusRepository repository;
    private final Optional<Cache> cache;
    private final Clock clock;
    private final Duration timeout;

    public DeviceStatus(DeviceStatusRepository repository, Optional<Cache> cache, Clock clock,
                        @Value("${robot.heartbeat.timeout-seconds:30}") long seconds) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("Heartbeat timeout must be positive");
        }
        this.repository = repository;
        this.cache = cache;
        this.clock = clock;
        this.timeout = Duration.ofSeconds(seconds);
    }

    public record Registration(String protocolType, int credentialVersion) {}

    public Optional<Registration> registration(String id) {
        return repository.findRegistration(id).map(row ->
                new Registration(row.protocolType(), row.credentialVersion()));
    }

    public View read(String id) {
        if (!id.matches("rb-[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid device ID");
        }
        Gate gate = repository.findGate(id).map(row ->
                new Gate(row.generation(), row.revision(), row.runningStatus(), row.active()))
                .orElseThrow(DeviceModels.Missing::new);
        if (!gate.active()) {
            return new View(id, "OFFLINE", gate.running());
        }
        State state = cache.flatMap(adapter -> adapter.get(id))
                .filter(value -> value.generation() == gate.generation() && value.revision() == gate.revision())
                .orElseGet(() -> refresh(id));
        long now = clock.millis();
        boolean online = state.generation() == gate.generation() && state.received() > 0
                && state.received() <= now && now - state.received() < timeout.toMillis();
        return new View(id, online ? "ONLINE" : "OFFLINE", gate.running());
    }

    public Availability availability() {
        long now = clock.millis();
        var row = repository.availability(now - timeout.toMillis(), now);
        long online = Math.max(0, Math.min(row.online(), row.active()));
        return new Availability(online, Math.max(0, row.active() - online));
    }

    public State refresh(String id) {
        State state = repository.loadState(id).map(row ->
                new State(row.generation(), row.revision(), row.sequence(), row.receivedMillis(), row.battery()))
                .orElse(new State(0, 0, 0, 0, null));
        if (state.received() > 0) {
            cache.ifPresent(adapter -> adapter.put(id, state, state.received() + timeout.toMillis()));
        }
        return state;
    }

    @Transactional
    public boolean acceptTelemetry(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis, int battery) {
        if (sequence <= 0 || eventMillis <= 0 || battery < 0 || battery > 100) {
            throw new IllegalArgumentException("Invalid telemetry");
        }
        return repository.reserveReceipt(id, generation, messageId, receivedMillis)
                && repository.updateTelemetry(id, generation, sequence, eventMillis, battery);
    }

    @Transactional
    public boolean acceptHeartbeat(String id, int generation, String messageId, long sequence,
                                   long eventMillis, long receivedMillis) {
        if (messageId == null || messageId.isBlank() || messageId.length() > 128
                || sequence <= 0 || eventMillis <= 0 || receivedMillis <= 0 || receivedMillis > clock.millis()) {
            throw new IllegalArgumentException("Invalid heartbeat metadata");
        }
        if (!repository.reserveReceipt(id, generation, messageId, receivedMillis)) {
            return false;
        }
        var next = new HeartbeatWatermark(messageId, sequence, eventMillis, Instant.ofEpochMilli(receivedMillis));
        var prior = repository.loadHeartbeat(id).map(row -> new Snapshot(row.generation(),
                new HeartbeatWatermark(row.messageId(), row.sequence(), row.eventMillis(),
                        Instant.ofEpochMilli(row.receivedMillis()))));
        if (prior.isPresent() && prior.get().generation() == generation && !prior.get().heartbeat().accepts(next)) {
            return false;
        }
        repository.incrementRevision(id);
        if (prior.isEmpty()) {
            return repository.insertHeartbeat(id, generation, messageId, sequence, eventMillis, receivedMillis);
        }
        return repository.updateHeartbeat(id, generation, messageId, sequence, eventMillis, receivedMillis);
    }
}
