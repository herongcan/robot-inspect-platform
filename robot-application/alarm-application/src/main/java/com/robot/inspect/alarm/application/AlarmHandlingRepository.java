package com.robot.inspect.alarm.application;

import java.util.Optional;

public interface AlarmHandlingRepository {
    record State(String conditionStatus, String handlingStatus, String deviceId) {}

    Optional<State> lockAlarm(String alarmId);

    void acknowledge(String alarmId, String actor);

    void startProcessing(String alarmId, String actor);

    void resolve(String alarmId, String actor, String description);

    void close(String alarmId, String actor);

    void appendSuccessAudit(String operationId, String actor, String alarmId, String actionCode, String traceId);
}
