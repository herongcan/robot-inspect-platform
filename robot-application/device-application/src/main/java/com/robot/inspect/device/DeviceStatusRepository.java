package com.robot.inspect.device;

import java.util.Optional;

public interface DeviceStatusRepository {
    record RegistrationRow(String protocolType, int credentialVersion) {}
    record GateRow(int generation, long revision, String runningStatus, boolean active) {}
    record StateRow(int generation, long revision, long sequence, long receivedMillis, Integer battery) {}
    record SnapshotRow(int generation, String messageId, long sequence, long eventMillis, long receivedMillis) {}
    record AvailabilityRow(long online, long active) {}

    Optional<RegistrationRow> findRegistration(String id);

    Optional<GateRow> findGate(String id);

    Optional<StateRow> loadState(String id);

    AvailabilityRow availability(long sinceMillis, long nowMillis);

    boolean reserveReceipt(String id, int generation, String messageId, long receivedMillis);

    boolean updateTelemetry(String id, int generation, long sequence, long eventMillis, int battery);

    Optional<SnapshotRow> loadHeartbeat(String id);

    void incrementRevision(String id);

    boolean insertHeartbeat(String id, int generation, String messageId, long sequence,
                            long eventMillis, long receivedMillis);

    boolean updateHeartbeat(String id, int generation, String messageId, long sequence,
                            long eventMillis, long receivedMillis);
}
