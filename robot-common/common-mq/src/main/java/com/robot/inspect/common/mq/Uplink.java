package com.robot.inspect.common.mq;

import java.util.Map;

public record Uplink(String messageId, String deviceId, String messageType, long timestamp,
                     long sequence, String traceId, String schemaVersion, Map<String, Object> payload,
                     String protocolType, int credentialVersion, long receivedMillis) {
    public static final String PROFILE = "robot.ingress.profile";
    public static final String STATUS = "robot.ingress.status";
    public static final String DEAD = STATUS + ".dead";
    public static final String NORMALIZED = "robot.ingress.normalized";
    public static final String TELEMETRY = "robot.telemetry.persist";
    public static final String ALARM = "robot.alarm.evaluate";
    public static final String LIVE = "robot.websocket.live";

    public record Profile(String protocolType, int credentialVersion) {}
}
