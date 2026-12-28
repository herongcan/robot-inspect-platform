package com.robot.inspect.device.rest;

import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.device.DeviceModels;
import com.robot.inspect.device.DeviceStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class DeviceStatusController {
    private final DeviceStatus status;

    public DeviceStatusController(DeviceStatus status) {
        this.status = status;
    }

    @GetMapping("/api/v1/devices/{deviceId}/status")
    public ApiResponse<DeviceStatus.View> read(@PathVariable String deviceId) {
        return ApiResponse.success(status.read(deviceId));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(DeviceModels.Missing.class)
    ResponseEntity<ApiResponse<Void>> missing() {
        return ResponseEntity.status(404).body(ApiResponse.error(404));
    }
}
