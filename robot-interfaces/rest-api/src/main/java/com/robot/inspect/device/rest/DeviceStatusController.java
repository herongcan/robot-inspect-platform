package com.robot.inspect.device.rest;

import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.device.DeviceStatus;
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
}
