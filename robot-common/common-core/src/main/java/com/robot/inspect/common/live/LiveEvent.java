package com.robot.inspect.common.live;

import java.util.Map;

public record LiveEvent(String type, String deviceId, long timestamp, Map<String, Object> data) {
    public static LiveEvent alarm(String deviceId, String alarmId, String field, String state) {
        return new LiveEvent("ALARM", deviceId, System.currentTimeMillis(), Map.of("alarmId", alarmId, field, state));
    }
}
