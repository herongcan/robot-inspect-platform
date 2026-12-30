package com.robot.inspect.device;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class DeviceStatusBehaviorTest {
    private static final String ID = "rb-" + "a".repeat(32);
    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void registrationAndReadUsePortRowsAndCachedGeneration() {
        var repository = new FakeRepository();
        repository.registration = Optional.of(new DeviceStatusRepository.RegistrationRow("MQTT_VENDOR_A", 3));
        var status = new DeviceStatus(repository, Optional.empty(), clock, 30);
        assertEquals(new DeviceStatus.Registration("MQTT_VENDOR_A", 3), status.registration(ID).orElseThrow());

        repository.gate = Optional.of(new DeviceStatusRepository.GateRow(3, 7, "IDLE", true));
        repository.state = Optional.of(new DeviceStatusRepository.StateRow(3, 7, 9,
                NOW.minusSeconds(10).toEpochMilli(), 88));
        var cache = new FakeCache();
        cache.value = Optional.of(new DeviceStatus.State(3, 7, 9, NOW.minusSeconds(10).toEpochMilli(), 88));
        status = new DeviceStatus(repository, Optional.of(cache), clock, 30);
        assertEquals(new DeviceStatus.View(ID, "ONLINE", "IDLE"), status.read(ID));
        assertFalse(repository.loaded);
    }

    @Test
    void refreshStoresOnlyReceivedSnapshotsWithDeadline() {
        var repository = new FakeRepository();
        var cache = new FakeCache();
        var status = new DeviceStatus(repository, Optional.of(cache), clock, 30);
        long received = NOW.minusSeconds(5).toEpochMilli();
        repository.state = Optional.of(new DeviceStatusRepository.StateRow(2, 4, 7, received, 90));
        assertEquals(new DeviceStatus.State(2, 4, 7, received, 90), status.refresh(ID));
        assertEquals(new DeviceStatus.State(2, 4, 7, received, 90), cache.lastState);
        assertEquals(received + 30_000, cache.lastDeadline);

        repository.state = Optional.empty();
        cache.lastState = null;
        assertEquals(new DeviceStatus.State(0, 0, 0, 0, null), status.refresh(ID));
        assertNull(cache.lastState);
    }

    @Test
    void availabilityClampsOnlineToActiveAndSplitsOffline() {
        var repository = new FakeRepository();
        repository.availability = new DeviceStatusRepository.AvailabilityRow(3, 2);
        var status = new DeviceStatus(repository, Optional.empty(), clock, 30);
        assertEquals(new DeviceStatus.Availability(2, 0), status.availability());
        repository.availability = new DeviceStatusRepository.AvailabilityRow(1, 3);
        assertEquals(new DeviceStatus.Availability(1, 2), status.availability());
    }

    @Test
    void telemetryValidatesThenReservesAndUpdates() {
        var repository = new FakeRepository();
        var status = new DeviceStatus(repository, Optional.empty(), clock, 30);
        assertThrows(IllegalArgumentException.class,
                () -> status.acceptTelemetry(ID, 3, "m1", 1, 1000, NOW.toEpochMilli(), 101));
        assertFalse(repository.reserved);

        repository.reserveResult = true;
        repository.updateTelemetryResult = true;
        assertTrue(status.acceptTelemetry(ID, 3, "m1", 5, 1000, NOW.toEpochMilli(), 50));
        assertTrue(repository.reserved);
        assertTrue(repository.telemetryUpdated);

        repository.reserveResult = false;
        assertFalse(status.acceptTelemetry(ID, 3, "m1", 5, 1000, NOW.toEpochMilli(), 50));
    }

    @Test
    void heartbeatRejectsReplayAndPersistsAcceptedWatermark() {
        var repository = new FakeRepository();
        var status = new DeviceStatus(repository, Optional.empty(), clock, 30);
        repository.reserveResult = true;
        repository.snapshot = Optional.of(new DeviceStatusRepository.SnapshotRow(
                3, "m0", 5, 1000, NOW.minusSeconds(5).toEpochMilli()));
        repository.updateHeartbeatResult = true;

        assertFalse(status.acceptHeartbeat(ID, 3, "m-stale", 5, 1000, NOW.toEpochMilli()));
        assertFalse(repository.revisionIncremented);

        assertTrue(status.acceptHeartbeat(ID, 3, "m1", 6, 2000, NOW.toEpochMilli()));
        assertTrue(repository.revisionIncremented);
        assertTrue(repository.heartbeatUpdated);
    }

    private static final class FakeRepository implements DeviceStatusRepository {
        Optional<RegistrationRow> registration = Optional.empty();
        Optional<GateRow> gate = Optional.empty();
        Optional<StateRow> state = Optional.empty();
        Optional<SnapshotRow> snapshot = Optional.empty();
        AvailabilityRow availability = new AvailabilityRow(0, 0);
        boolean loaded;
        boolean reserved;
        boolean reserveResult;
        boolean telemetryUpdated;
        boolean updateTelemetryResult;
        boolean revisionIncremented;
        boolean heartbeatUpdated;
        boolean updateHeartbeatResult;

        @Override
        public Optional<RegistrationRow> findRegistration(String id) {
            return registration;
        }

        @Override
        public Optional<GateRow> findGate(String id) {
            return gate;
        }

        @Override
        public Optional<StateRow> loadState(String id) {
            loaded = true;
            return state;
        }

        @Override
        public AvailabilityRow availability(long sinceMillis, long nowMillis) {
            return availability;
        }

        @Override
        public boolean reserveReceipt(String id, int generation, String messageId, long receivedMillis) {
            reserved = true;
            return reserveResult;
        }

        @Override
        public boolean updateTelemetry(String id, int generation, long sequence, long eventMillis, int battery) {
            telemetryUpdated = true;
            return updateTelemetryResult;
        }

        @Override
        public Optional<SnapshotRow> loadHeartbeat(String id) {
            return snapshot;
        }

        @Override
        public void incrementRevision(String id) {
            revisionIncremented = true;
        }

        @Override
        public boolean insertHeartbeat(String id, int generation, String messageId, long sequence,
                                       long eventMillis, long receivedMillis) {
            return heartbeatUpdated = updateHeartbeatResult;
        }

        @Override
        public boolean updateHeartbeat(String id, int generation, String messageId, long sequence,
                                       long eventMillis, long receivedMillis) {
            return heartbeatUpdated = updateHeartbeatResult;
        }
    }

    private static final class FakeCache implements DeviceStatus.Cache {
        Optional<DeviceStatus.State> value = Optional.empty();
        DeviceStatus.State lastState;
        long lastDeadline;
        boolean loaded;

        @Override
        public Optional<DeviceStatus.State> get(String id) {
            loaded = true;
            return value;
        }

        @Override
        public void put(String id, DeviceStatus.State state, long deadline) {
            lastState = state;
            lastDeadline = deadline;
        }
    }
}
