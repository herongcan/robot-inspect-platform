package com.robot.inspect.device;

import static com.robot.inspect.device.DeviceModels.*;

public interface DeviceStore {
    Listing list(String id, String type, String mapId, String onlineStatus, long offset, int limit);

    Access lock(String id);

    void insert(String id, Registration input);

    void edit(String id, Edit edit);

    void enable(String id);

    void reserve(Operation op, String key);

    void complete(Operation op);

    void notApplied(Operation op);

    boolean queueBlock(Operation op, boolean lateRisk);

    Operation claim(String operationId);

    void blockResult(Operation op, boolean confirmed, boolean manual, boolean lateRisk);
}
