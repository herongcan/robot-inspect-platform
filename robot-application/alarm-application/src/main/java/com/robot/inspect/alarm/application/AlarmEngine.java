package com.robot.inspect.alarm.application;

import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.mq.Uplink;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

public class AlarmEngine {
    public enum Operator {
        GT, GTE, LT, LTE, EQ, NE;

        public boolean matches(int delta) {
            return switch (this) {
                case GT -> delta > 0;
                case GTE -> delta >= 0;
                case LT -> delta < 0;
                case LTE -> delta <= 0;
                case EQ -> delta == 0;
                case NE -> delta != 0;
            };
        }

        public boolean validRecovery(BigDecimal threshold, BigDecimal recovery) {
            if (recovery == null) return true;
            return switch (this) {
                case GT, GTE -> recovery.compareTo(threshold) <= 0;
                case LT, LTE -> recovery.compareTo(threshold) >= 0;
                case EQ, NE -> false;
            };
        }
    }

    private record Rule(String id, Operator operator, BigDecimal threshold, BigDecimal recovery,
                        int seconds, String level, int version) {}

    private final AlarmEvaluationRepository repository;
    private final ApplicationEventPublisher events;

    public AlarmEngine(AlarmEvaluationRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    @Transactional
    public void accept(Uplink message) {
        if (!"TELEMETRY".equals(message.messageType()) || message.sequence() <= 0 || message.timestamp() <= 0) return;
        var deviceType = repository.lockDeviceType(message.deviceId(), message.credentialVersion());
        if (deviceType.isEmpty()) return;
        var metrics = new LinkedHashMap<String, Object>();
        for (String field : List.of("batteryLevel", "x", "y", "theta")) {
            if (message.payload().containsKey(field)) metrics.put(field, message.payload().get(field));
        }
        if (message.payload().get("metric") instanceof String metric && !metrics.containsKey(metric)) {
            metrics.put(metric, message.payload().get("value"));
        }
        for (var entry : metrics.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList()) {
            if (!(entry.getValue() instanceof Number value) || !Double.isFinite(value.doubleValue())) continue;
            var decimal = new BigDecimal(value.toString());
            if (decimal.precision() - decimal.scale() > 16 || decimal.stripTrailingZeros().scale() > 8) continue;
            var rules = repository.lockRules(entry.getKey(), message.deviceId(), deviceType.get());
            for (var row : rules) {
                apply(new Rule(row.id(), Operator.valueOf(row.operator()), row.threshold(),
                        row.recoveryThreshold(), row.durationSeconds(), row.alarmLevel(), row.version()),
                        message, entry.getKey(), decimal);
            }
        }
    }

    private void apply(Rule rule, Uplink event, String metric, BigDecimal value) {
        String device = event.deviceId();
        repository.ensureState(rule.id(), device);
        var old = repository.lockState(rule.id(), device);
        boolean sameGeneration = old.generation() == event.credentialVersion();
        if (old.generation() > event.credentialVersion() || (sameGeneration
                && (event.sequence() <= old.sequence() || event.timestamp() < old.eventMillis()))) return;
        Long since = sameGeneration && old.ruleVersion() == rule.version() ? old.sinceMillis() : null;
        String key = device + ":" + rule.id() + ":" + metric;
        var active = repository.lockActiveAlarmId(key);
        Instant timestamp = Instant.ofEpochMilli(event.timestamp());
        if (active.isPresent()) {
            BigDecimal recovery = rule.recovery() == null ? rule.threshold() : rule.recovery();
            if (!rule.operator().matches(value.compareTo(recovery))) {
                repository.markRecovered(key, timestamp);
                events.publishEvent(LiveEvent.alarm(device, active.get(), "conditionStatus", "RECOVERED"));
            }
            since = null;
        } else if (!rule.operator().matches(value.compareTo(rule.threshold()))) {
            since = null;
        } else {
            if (since == null) since = event.timestamp();
            if (event.timestamp() - since >= rule.seconds() * 1000L) {
                String alarmId = UUID.randomUUID().toString();
                repository.insert(new AlarmEvaluationRepository.AlarmInsert(alarmId,
                        UUID.randomUUID().toString(), device, rule.id(), metric, value, rule.level(), timestamp));
                events.publishEvent(LiveEvent.alarm(device, alarmId, "conditionStatus", "ACTIVE"));
                since = null;
            }
        }
        repository.updateState(new AlarmEvaluationRepository.StateUpdate(event.credentialVersion(),
                rule.version(), event.sequence(), event.timestamp(), since, rule.id(), device));
    }
}
