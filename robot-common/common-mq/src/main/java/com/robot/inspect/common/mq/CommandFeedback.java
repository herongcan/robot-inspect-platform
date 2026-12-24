package com.robot.inspect.common.mq;

import java.util.Map;

public record CommandFeedback(String commandId, String deviceId, int credentialVersion, String type,
                              Map<String, Object> result) {
    public static final String QUEUE = "robot.command.feedback";
}
