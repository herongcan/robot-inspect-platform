package com.robot.inspect.telemetry.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.mq.Uplink;
import java.util.List;

public interface TelemetryRepository {
    void accept(List<Uplink> events);
    JsonNode latest(String device, String metric);
    JsonNode history(String device, String metric, long start, long end, Integer windowSeconds);
}
