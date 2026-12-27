package com.robot.inspect.command.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.command.application.DeviceCommands;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class DeviceCommandController {
    private final DeviceCommands commands;

    public DeviceCommandController(DeviceCommands commands) {
        this.commands = commands;
    }

    @PostMapping("/devices/{deviceId}/commands")
    ApiResponse<DeviceCommands.Command> create(@PathVariable String deviceId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody JsonNode body, Authentication auth) {
        var user = (UserSecurity) auth.getPrincipal();
        return ApiResponse.success(commands.create(deviceId, user.userId(), key, body));
    }

    @GetMapping("/commands/{id}")
    ApiResponse<DeviceCommands.Command> get(@PathVariable String id) {
        return ApiResponse.success(commands.get(id));
    }

    @GetMapping("/commands")
    ApiResponse<PageResult<DeviceCommands.Command>> list(@RequestParam(required = false) Integer pageNum,
                                                         @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(commands.list(PageRequest.of(pageNum, pageSize)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResponse<Void>> rejected(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(ApiResponse.error(error.getStatusCode().value()));
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
