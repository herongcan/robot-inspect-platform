package com.robot.inspect.common.mq;

import java.util.Map;

public record CommandDispatch(String commandId, int version, String deviceId, String protocolType,
                              String commandType, long expiresMillis, Map<String, Object> payload) {
    public static final String SEND = "robot.command.send";
    public static final String AUTHORIZE = "robot.command.authorize";
    public static final String PUBACK = "PUBACK";
    public static final String REJECTED = "REJECTED";
}
