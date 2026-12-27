package com.robot.inspect.alarm.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface AlarmEvaluationRepository {
    record RuleRow(String id, String operator, BigDecimal threshold, BigDecimal recoveryThreshold,
                   int durationSeconds, String alarmLevel, int version) {}

    record StateRow(int generation, int ruleVersion, long sequence, long eventMillis, Long sinceMillis) {}

    record AlarmInsert(String alarmId, String instanceId, String deviceId, String ruleId, String metric,
                       BigDecimal triggerValue, String alarmLevel, Instant triggeredAt) {}

    record StateUpdate(int generation, int ruleVersion, long sequence, long eventMillis, Long sinceMillis,
                       String ruleId, String deviceId) {}

    Optional<String> lockDeviceType(String deviceId, int credentialVersion);

    List<RuleRow> lockRules(String metric, String deviceId, String deviceType);

    void ensureState(String ruleId, String deviceId);

    StateRow lockState(String ruleId, String deviceId);

    Optional<String> lockActiveAlarmId(String activeKey);

    void markRecovered(String activeKey, Instant recoveredAt);

    void insert(AlarmInsert alarm);

    void updateState(StateUpdate state);
}
