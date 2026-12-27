package com.robot.inspect.alarm.rest;

import com.robot.inspect.alarm.application.AlarmEngine;
import com.robot.inspect.alarm.application.AlarmHandling;
import com.robot.inspect.alarm.application.AlarmHandlingException;
import com.robot.inspect.alarm.application.AlarmManagementService;
import com.robot.inspect.alarm.application.AlarmRuleException;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageResult;
import com.robot.inspect.common.web.RequestTraceFilter;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.math.BigDecimal;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
class AlarmController {
    private final AlarmManagementService management;
    private final AlarmHandling handling;

    AlarmController(AlarmManagementService management, AlarmHandling handling) {
        this.management = management;
        this.handling = handling;
    }

    record RuleInput(String ruleName, String deviceType, String deviceId, String metric, AlarmEngine.Operator operator,
                     BigDecimal threshold, BigDecimal recoveryThreshold, Integer durationSeconds, String alarmLevel,
                     Boolean enabled, Integer version) {
        AlarmManagementService.Command command() {
            return new AlarmManagementService.Command(ruleName, deviceType, deviceId, metric, operator, threshold,
                    recoveryThreshold, durationSeconds, alarmLevel, enabled, version);
        }
    }

    @PostMapping("/alarm-rules")
    ApiResponse<Map<String, Object>> create(@RequestBody RuleInput rule) {
        return ApiResponse.success(management.create(rule.command()));
    }

    @PutMapping("/alarm-rules/{id}")
    ResponseEntity<ApiResponse<Map<String, Object>>> edit(@PathVariable String id, @RequestBody RuleInput rule) {
        return ResponseEntity.ok(ApiResponse.success(management.edit(id, rule.command())));
    }

    @GetMapping("/alarm-rules")
    ApiResponse<PageResult<Map<String, Object>>> rules(@RequestParam(required = false) Integer pageNum,
                                                       @RequestParam(required = false) Integer pageSize) {
        var page = management.rules(pageNum, pageSize);
        return ApiResponse.success(new PageResult<>(page.total(), page.records()));
    }

    @GetMapping("/alarms")
    ApiResponse<PageResult<Map<String, Object>>> alarms(@RequestParam(required = false) Integer pageNum,
                                                        @RequestParam(required = false) Integer pageSize) {
        var page = management.alarms(pageNum, pageSize);
        return ApiResponse.success(new PageResult<>(page.total(), page.records()));
    }

    @GetMapping("/alarms/{id}")
    ApiResponse<Map<String, Object>> alarm(@PathVariable String id) {
        return ApiResponse.success(management.alarm(id));
    }

    record HandlingInput(String description) {}

    @PostMapping("/alarms/{id}/{action:acknowledge|start-processing|resolve|close}")
    ApiResponse<Map<String, Object>> handle(@PathVariable String id, @PathVariable String action,
            @RequestBody(required = false) HandlingInput body, org.springframework.security.core.Authentication auth) {
        var principal = (UserSecurity) auth.getPrincipal();
        handling.apply(id, AlarmHandling.Action.valueOf(action.replace('-', '_').toUpperCase(java.util.Locale.ROOT)),
                principal.userId(), RequestTraceFilter.currentId(), body == null ? null : body.description());
        return alarm(id);
    }

    @ExceptionHandler(AlarmHandlingException.class)
    ResponseEntity<ApiResponse<Void>> rejected(AlarmHandlingException error) {
        int code = switch (error.kind()) {
            case BAD_REQUEST -> 400;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
        };
        return ResponseEntity.status(code).body(ApiResponse.error(code));
    }

    @ExceptionHandler(AlarmRuleException.class)
    ResponseEntity<ApiResponse<Void>> rejected(AlarmRuleException error) {
        int code = switch (error.kind()) {
            case BAD_REQUEST -> 400;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
        };
        return ResponseEntity.status(code).body(ApiResponse.error(code));
    }

    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
