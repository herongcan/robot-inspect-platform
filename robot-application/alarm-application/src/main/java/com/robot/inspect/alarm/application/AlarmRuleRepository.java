package com.robot.inspect.alarm.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface AlarmRuleRepository {
    record Draft(String ruleId, String ruleName, String deviceType, String deviceId, String metric, String operator,
                 BigDecimal threshold, BigDecimal recoveryThreshold, Integer durationSeconds, String alarmLevel,
                 Boolean enabled, Integer version) {}

    void insert(Draft draft);

    int update(String ruleId, Draft draft, int version);

    Optional<Map<String, Object>> findRule(String ruleId);

    long countRules();

    List<Map<String, Object>> listRules(int limit, long offset);

    Optional<Map<String, Object>> findAlarm(String alarmId);

    long countAlarms();

    long countActiveAlarms();

    List<Map<String, Object>> listAlarms(int limit, long offset);
}
