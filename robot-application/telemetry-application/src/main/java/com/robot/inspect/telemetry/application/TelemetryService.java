package com.robot.inspect.telemetry.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.mq.Uplink;
import java.util.List;

public class TelemetryService {
    private final TelemetryRepository repository;

    public TelemetryService(TelemetryRepository repository) {
        this.repository = repository;
    }

    public void accept(List<Uplink> events) {
        repository.accept(events);
    }

    public JsonNode latest(String device, String metric) {
        return repository.latest(device, metric);
    }

    public JsonNode history(String device, String metric, long start, long end, Integer windowSeconds) {
        return repository.history(device, metric, start, end, windowSeconds);
    }
}
