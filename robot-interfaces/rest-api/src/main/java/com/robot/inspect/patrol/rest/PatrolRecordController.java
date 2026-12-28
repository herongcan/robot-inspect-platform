package com.robot.inspect.patrol.rest;

import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import com.robot.inspect.patrol.application.PatrolRecords;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/patrol-records")
class PatrolRecordController {
    private final PatrolRecords records;
    PatrolRecordController(PatrolRecords records) {
        this.records = records;
    }

    @GetMapping
    ApiResponse<PageResult<PatrolRecords.Record>> list(@RequestParam(required=false) String taskId,
            @RequestParam(required=false) String deviceId, @RequestParam(required=false) String routeId,
            @RequestParam(required=false) String pointId, @RequestParam(required=false) String metric,
            @RequestParam(required=false) String start, @RequestParam(required=false) String end,
            @RequestParam(required=false) Integer pageNum, @RequestParam(required=false) Integer pageSize) {
        return ApiResponse.success(records.find(new PatrolRecords.Query(taskId,deviceId,routeId,pointId,metric,
                start == null ? null : Instant.parse(start),end == null ? null : Instant.parse(end)),
                PageRequest.of(pageNum,pageSize)));
    }

    @GetMapping("/{recordId}")
    ResponseEntity<?> get(@PathVariable String recordId) {
        var record = records.get(recordId);
        if (record.isEmpty()) return ResponseEntity.status(404).body(ApiResponse.error(404));
        return ResponseEntity.ok(ApiResponse.success(record.orElseThrow()));
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }
}
