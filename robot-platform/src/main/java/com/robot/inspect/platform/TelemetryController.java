package com.robot.inspect.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.ApiResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/devices/{deviceId}/telemetry")
@ConditionalOnProperty(name = "robot.telemetry.enabled", havingValue = "true")
class TelemetryController {
    private final TelemetryStore store;

    TelemetryController(TelemetryStore store) {
        this.store = store;
    }

    @GetMapping({"","/latest"})
    ApiResponse<JsonNode> latest(@PathVariable String deviceId,
                                 @RequestParam(defaultValue = "battery") String metric) {
        return ApiResponse.success(store.latest(deviceId, metric));
    }

    @GetMapping("/history")
    ApiResponse<JsonNode> history(@PathVariable String deviceId, @RequestParam(defaultValue = "battery") String metric,
                                  @RequestParam String start, @RequestParam String end,
                                  @RequestParam(required = false) Integer windowSeconds) {
        return ApiResponse.success(store.history(deviceId, metric, Instant.parse(start).toEpochMilli(),
                Instant.parse(end).toEpochMilli(), windowSeconds));
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class, ArithmeticException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }
}
