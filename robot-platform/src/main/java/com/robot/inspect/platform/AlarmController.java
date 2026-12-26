package com.robot.inspect.platform;

import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
class AlarmController {
    private final JdbcTemplate jdbc;
    private final AlarmHandling handling;

    AlarmController(JdbcTemplate jdbc, AlarmHandling handling) {
        this.jdbc = jdbc;
        this.handling = handling;
    }

    record RuleInput(String ruleName, String deviceType, String deviceId, String metric, AlarmEngine.Operator operator,
                     BigDecimal threshold, BigDecimal recoveryThreshold, Integer durationSeconds, String alarmLevel,
                     Boolean enabled, Integer version) {}

    @PostMapping("/alarm-rules")
    ApiResponse<Map<String,Object>> create(@RequestBody RuleInput rule) {
        validate(rule);
        String id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO alarm_rule(rule_id,rule_name,device_type,device_id,metric,operator,threshold,
                recovery_threshold,duration_seconds,alarm_level,enabled)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """,id,rule.ruleName(),rule.deviceType(),rule.deviceId(),rule.metric(),rule.operator().name(),
                rule.threshold(),rule.recoveryThreshold(),rule.durationSeconds(),rule.alarmLevel(),
                rule.enabled()==null || rule.enabled());
        return ApiResponse.success(one("alarm_rule","rule_id",id));
    }

    @PutMapping("/alarm-rules/{id}")
    ResponseEntity<ApiResponse<Map<String,Object>>> edit(@PathVariable String id,@RequestBody RuleInput rule) {
        validate(rule);
        if (rule.version()==null || rule.enabled()==null) throw new IllegalArgumentException("Version and enabled required");
        int rows=jdbc.update("""
                UPDATE alarm_rule SET rule_name=?,operator=?,threshold=?,recovery_threshold=?,duration_seconds=?,
                    alarm_level=?,enabled=?,version=version+1
                WHERE rule_id=? AND version=? AND metric=?
                    AND device_type <=> ? AND device_id <=> ?
                """,rule.ruleName(),rule.operator().name(),rule.threshold(),rule.recoveryThreshold(),
                rule.durationSeconds(),rule.alarmLevel(),rule.enabled(),id,rule.version(),rule.metric(),
                rule.deviceType(),rule.deviceId());
        if(rows==0) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT);
        return ResponseEntity.ok(ApiResponse.success(one("alarm_rule","rule_id",id)));
    }

    @GetMapping("/alarm-rules")
    ApiResponse<PageResult<Map<String,Object>>> rules(@RequestParam(required=false) Integer pageNum,
                                                       @RequestParam(required=false) Integer pageSize) {
        return ApiResponse.success(list("alarm_rule",PageRequest.of(pageNum,pageSize)));
    }

    @GetMapping("/alarms")
    ApiResponse<PageResult<Map<String,Object>>> alarms(@RequestParam(required=false) Integer pageNum,
                                                        @RequestParam(required=false) Integer pageSize) {
        return ApiResponse.success(list("alarm_record",PageRequest.of(pageNum,pageSize)));
    }

    @GetMapping("/alarms/{id}")
    ApiResponse<Map<String,Object>> alarm(@PathVariable String id) {
        return ApiResponse.success(one("alarm_record","alarm_id",id));
    }

    record HandlingInput(String description) {}

    @PostMapping("/alarms/{id}/{action:acknowledge|start-processing|resolve|close}")
    ApiResponse<Map<String,Object>> handle(@PathVariable String id, @PathVariable String action,
            @RequestBody(required=false) HandlingInput body, org.springframework.security.core.Authentication auth) {
        var principal = (com.robot.inspect.common.security.UserSecurity) auth.getPrincipal();
        handling.apply(id, AlarmHandling.Action.valueOf(action.replace('-','_').toUpperCase(java.util.Locale.ROOT)),
                principal.userId(), com.robot.inspect.common.web.RequestTraceFilter.currentId(),
                body == null ? null : body.description());
        return alarm(id);
    }

    private Map<String,Object> one(String table,String key,String id) {
        return jdbc.queryForList("SELECT * FROM "+table+" WHERE "+key+"=?",id).stream().findFirst()
                .map(this::project).orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND));
    }

    private PageResult<Map<String,Object>> list(String table,PageRequest page) {
        return new PageResult<>(jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Long.class),
                jdbc.queryForList("SELECT * FROM "+table+" ORDER BY id DESC LIMIT ? OFFSET ?",page.pageSize(),
                        page.offset()).stream().map(this::project).toList());
    }

    private Map<String,Object> project(Map<String,Object> row) {
        var result=new java.util.LinkedHashMap<String,Object>();
        row.forEach((key,value) -> {
            if (!"id".equals(key) && !"active_key".equals(key)) {
                var matcher=java.util.regex.Pattern.compile("_([a-z])").matcher(key);
                result.put(matcher.replaceAll(match -> match.group(1).toUpperCase(java.util.Locale.ROOT)),value);
            }
        });
        return result;
    }

    private void validate(RuleInput rule) {
        if (rule.ruleName()==null || rule.ruleName().isBlank() || rule.ruleName().length()>128
                || rule.metric()==null || !rule.metric().matches("[A-Za-z][A-Za-z0-9_]{0,63}")
                || rule.operator()==null || !fits(rule.threshold())
                || (rule.recoveryThreshold()!=null && !fits(rule.recoveryThreshold()))
                || !rule.operator().validRecovery(rule.threshold(),rule.recoveryThreshold())
                || rule.durationSeconds()==null || rule.durationSeconds()<0
                || rule.alarmLevel()==null || !rule.alarmLevel().matches("[A-Z][A-Z_]{0,31}")
                || (rule.deviceType()!=null && (rule.deviceType().isBlank() || rule.deviceType().length()>32))
                || (rule.deviceId()!=null && !rule.deviceId().matches("rb-[a-f0-9]{32}"))) {
            throw new IllegalArgumentException("Invalid alarm rule");
        }
    }

    private boolean fits(BigDecimal value) {
        return value!=null && value.precision()-value.scale()<=16 && value.stripTrailingZeros().scale()<=8;
    }

    @ExceptionHandler({IllegalArgumentException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    ResponseEntity<ApiResponse<Void>> rejected(org.springframework.web.server.ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(ApiResponse.error(error.getStatusCode().value()));
    }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
