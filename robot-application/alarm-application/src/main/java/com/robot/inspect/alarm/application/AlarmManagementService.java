package com.robot.inspect.alarm.application;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.robot.inspect.alarm.application.AlarmRuleException.Kind.BAD_REQUEST;
import static com.robot.inspect.alarm.application.AlarmRuleException.Kind.CONFLICT;
import static com.robot.inspect.alarm.application.AlarmRuleException.Kind.NOT_FOUND;

public class AlarmManagementService {
    public record Command(String ruleName, String deviceType, String deviceId, String metric,
                          AlarmEngine.Operator operator, BigDecimal threshold, BigDecimal recoveryThreshold,
                          Integer durationSeconds, String alarmLevel, Boolean enabled, Integer version) {}

    public record Page(long total, List<Map<String, Object>> records) {}

    private final AlarmRuleRepository repository;

    public AlarmManagementService(AlarmRuleRepository repository) {
        this.repository = repository;
    }

    public Map<String, Object> create(Command command) {
        validate(command);
        String id = UUID.randomUUID().toString();
        boolean enabled = command.enabled() == null || command.enabled();
        repository.insert(new AlarmRuleRepository.Draft(id, command.ruleName(), command.deviceType(),
                command.deviceId(), command.metric(), command.operator().name(), command.threshold(),
                command.recoveryThreshold(), command.durationSeconds(), command.alarmLevel(), enabled, null));
        return project(repository.findRule(id).orElseThrow(
                () -> new IllegalStateException("Created alarm rule is unavailable")));
    }

    public Map<String, Object> edit(String id, Command command) {
        validate(command);
        if (command.version() == null || command.enabled() == null) {
            throw new AlarmRuleException(BAD_REQUEST);
        }
        int rows = repository.update(id, new AlarmRuleRepository.Draft(id, command.ruleName(), command.deviceType(),
                command.deviceId(), command.metric(), command.operator().name(), command.threshold(),
                command.recoveryThreshold(), command.durationSeconds(), command.alarmLevel(), command.enabled(),
                command.version()), command.version());
        if (rows == 0) {
            throw new AlarmRuleException(CONFLICT);
        }
        return project(repository.findRule(id).orElseThrow(
                () -> new IllegalStateException("Updated alarm rule is unavailable")));
    }

    public Page rules(Integer pageNum, Integer pageSize) {
        var page = page(pageNum, pageSize);
        return new Page(repository.countRules(), repository.listRules(page.size(), page.offset()).stream()
                .map(this::project).toList());
    }

    public Page alarms(Integer pageNum, Integer pageSize) {
        var page = page(pageNum, pageSize);
        return new Page(repository.countAlarms(), repository.listAlarms(page.size(), page.offset()).stream()
                .map(this::project).toList());
    }

    public long activeAlarmCount() {
        return repository.countActiveAlarms();
    }

    public Map<String, Object> alarm(String id) {
        return repository.findAlarm(id).map(this::project).orElseThrow(() -> new AlarmRuleException(NOT_FOUND));
    }

    private void validate(Command rule) {
        if (rule == null || rule.ruleName() == null || rule.ruleName().isBlank() || rule.ruleName().length() > 128
                || rule.metric() == null || !rule.metric().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                || rule.operator() == null || !fits(rule.threshold())
                || (rule.recoveryThreshold() != null && !fits(rule.recoveryThreshold()))
                || !rule.operator().validRecovery(rule.threshold(), rule.recoveryThreshold())
                || rule.durationSeconds() == null || rule.durationSeconds() < 0
                || rule.alarmLevel() == null || !rule.alarmLevel().matches("[A-Z][A-Z_]{0,31}")
                || (rule.deviceType() != null && (rule.deviceType().isBlank() || rule.deviceType().length() > 32))
                || (rule.deviceId() != null && !rule.deviceId().matches("rb-[a-f0-9]{32}"))) {
            throw new AlarmRuleException(BAD_REQUEST);
        }
    }

    private boolean fits(BigDecimal value) {
        return value != null && value.precision() - value.scale() <= 16 && value.stripTrailingZeros().scale() <= 8;
    }

    private PageRequest page(Integer pageNum, Integer pageSize) {
        int number = pageNum == null ? 1 : pageNum;
        int size = pageSize == null ? 20 : pageSize;
        if (number < 1 || size < 1 || size > 100) {
            throw new AlarmRuleException(BAD_REQUEST);
        }
        return new PageRequest(size, (long) (number - 1) * size);
    }

    private Map<String, Object> project(Map<String, Object> row) {
        var result = new LinkedHashMap<String, Object>();
        row.forEach((key, value) -> {
            if (!"id".equals(key) && !"active_key".equals(key)) {
                var matcher = Pattern.compile("_([a-z])").matcher(key);
                result.put(matcher.replaceAll(match -> match.group(1).toUpperCase(java.util.Locale.ROOT)), value);
            }
        });
        return result;
    }

    private record PageRequest(int size, long offset) {}
}
