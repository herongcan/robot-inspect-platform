package com.robot.inspect.command.application;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.Instant;

public interface CommandDispatcher {
    DeviceCommands.Command enqueue(String device, String task, String type, JsonNode payload,
                                   String actor, String key, Instant expires, Instant now);
}
