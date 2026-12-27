package com.robot.inspect.patrol.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import com.robot.inspect.patrol.application.PatrolResources;
import com.robot.inspect.patrol.application.PatrolRoutes;
import com.robot.inspect.patrol.application.PatrolTasks;
import com.robot.inspect.patrol.application.TaskDispatch;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static com.robot.inspect.patrol.application.PatrolResourceKind.*;

@RestController
@RequestMapping("/api/v1")
public class PatrolResourceController {
    private final PatrolResources resources;

    private final PatrolRoutes routes;

    private final PatrolTasks tasks;
    private final TaskDispatch dispatch;
    private final boolean dispatchEnabled;

    public PatrolResourceController(PatrolResources resources, PatrolRoutes routes, PatrolTasks tasks, TaskDispatch dispatch,
                             org.springframework.core.env.Environment env) {
        this.resources = resources;
        this.routes = routes;
        this.tasks = tasks;
        this.dispatch = dispatch;
        dispatchEnabled = env.getProperty("robot.ingress.enabled", Boolean.class, false)
                && env.getProperty("robot.command.enabled", Boolean.class, false)
                && env.getProperty("robot.dispatch.enabled", Boolean.class, false);
    }

    @PostMapping("/plans")
    ApiResponse<PatrolTasks.Plan> createPlan(@RequestBody JsonNode body) {
        return ApiResponse.success(tasks.save(null, body));
    }

    @PutMapping("/plans/{id}")
    ApiResponse<PatrolTasks.Plan> editPlan(@PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.success(tasks.save(id, body));
    }

    @GetMapping("/plans")
    ApiResponse<PageResult<PatrolTasks.Plan>> listPlans(@RequestParam(required = false) Integer pageNum,
                                                       @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(tasks.plans(PageRequest.of(pageNum, pageSize)));
    }

    @GetMapping("/plans/{id}")
    ApiResponse<PatrolTasks.Plan> getPlan(@PathVariable String id) {
        return ApiResponse.success(tasks.plan(id, false));
    }

    @PostMapping({"/plans/{id}/enable", "/plans/{id}/disable"})
    ApiResponse<PatrolTasks.Plan> enablePlan(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.success(tasks.enable(id, request.getRequestURI().endsWith("/enable")));
    }

    @PostMapping("/plans/{id}/trigger")
    ApiResponse<PatrolTasks.Task> trigger(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        java.time.Instant time = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        if (body != null && body.has("scheduledTime")) {
            time = java.time.Instant.parse(PatrolResources.required(body, "scheduledTime", 40));
        }
        return ApiResponse.success(tasks.trigger(id, time));
    }

    @DeleteMapping("/plans/{id}")
    ApiResponse<Void> deletePlan(@PathVariable String id) {
        tasks.delete(id);
        return ApiResponse.success(null);
    }

    @PostMapping("/tasks")
    ApiResponse<PatrolTasks.Task> manual(@RequestBody JsonNode body) {
        return ApiResponse.success(tasks.manual(body));
    }

    @GetMapping("/tasks")
    ApiResponse<PageResult<PatrolTasks.Task>> listTasks(@RequestParam(required = false) Integer pageNum,
                                                       @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(tasks.tasks(PageRequest.of(pageNum, pageSize)));
    }

    @PostMapping("/tasks/{id}/{action:dispatch|pause|resume|cancel}")
    ApiResponse<PatrolTasks.Task> control(@PathVariable String id, @PathVariable String action,
                                          @RequestBody JsonNode body) {
        int version = PatrolTasks.number(body, "version", -1);
        if (version < 0) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        }
        if ("dispatch".equals(action) && dispatchEnabled) {
            return ApiResponse.success(dispatch.assign(id, version).orElseThrow(() ->
                    new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT)));
        }
        return ApiResponse.success(tasks.control(id, version, action));
    }

    @GetMapping("/tasks/{id}")
    ApiResponse<PatrolTasks.Task> getTask(@PathVariable String id) {
        return ApiResponse.success(tasks.task(id));
    }

    @ExceptionHandler({IllegalArgumentException.class, java.time.DateTimeException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @PostMapping("/routes")
    ApiResponse<PatrolRoutes.Route> createRoute(@RequestBody JsonNode body) {
        return ApiResponse.success(routes.create(body));
    }

    @GetMapping("/routes")
    ApiResponse<PageResult<PatrolRoutes.Route>> listRoutes(@RequestParam(required = false) Integer pageNum,
                                                          @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(routes.list(PageRequest.of(pageNum, pageSize)));
    }

    @GetMapping("/routes/{id}")
    ApiResponse<PatrolRoutes.Route> getRoute(@PathVariable String id) {
        return ApiResponse.success(routes.get(id));
    }

    @DeleteMapping("/routes/{id}")
    ApiResponse<Void> deleteRoute(@PathVariable String id) {
        routes.delete(id);
        return ApiResponse.success(null);
    }

    @PostMapping("/maps")
    ApiResponse<Map<String, Object>> createMAP(@RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(MAP, null, null, body));
    }

    @GetMapping("/maps")
    ApiResponse<PageResult<Map<String, Object>>> listMAP(
            @RequestParam(required = false) Integer pageNum, @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(resources.list(MAP, null, PageRequest.of(pageNum, pageSize)));
    }

    @GetMapping("/maps/{id}")
    ApiResponse<Map<String, Object>> getMAP(@PathVariable String id) {
        return ApiResponse.success(resources.get(MAP, null, id));
    }

    @PutMapping("/maps/{id}")
    ApiResponse<Map<String, Object>> editMAP(@PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(MAP, null, id, body));
    }

    @PostMapping({"/maps/{id}/enable", "/maps/{id}/disable"})
    ApiResponse<Map<String, Object>> changeMAP(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.success(resources.setEnabled(MAP, null, id, request.getRequestURI().endsWith("/enable")));
    }

    @DeleteMapping("/maps/{id}")
    ApiResponse<Void> deleteMAP(@PathVariable String id) {
        resources.delete(MAP, null, id);
        return ApiResponse.success(null);
    }

    @PostMapping("/maps/{mapId}/areas")
    ApiResponse<Map<String, Object>> createAREA(@PathVariable String mapId, @RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(AREA, mapId, null, body));
    }

    @GetMapping("/maps/{mapId}/areas")
    ApiResponse<PageResult<Map<String, Object>>> listAREA(@PathVariable String mapId,
            @RequestParam(required = false) Integer pageNum, @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(resources.list(AREA, mapId, PageRequest.of(pageNum, pageSize)));
    }

    @GetMapping("/maps/{mapId}/areas/{id}")
    ApiResponse<Map<String, Object>> getAREA(@PathVariable String mapId, @PathVariable String id) {
        return ApiResponse.success(resources.get(AREA, mapId, id));
    }

    @PutMapping("/maps/{mapId}/areas/{id}")
    ApiResponse<Map<String, Object>> editAREA(@PathVariable String mapId, @PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(AREA, mapId, id, body));
    }

    @PostMapping({"/maps/{mapId}/areas/{id}/enable", "/maps/{mapId}/areas/{id}/disable"})
    ApiResponse<Map<String, Object>> changeAREA(@PathVariable String mapId, @PathVariable String id, HttpServletRequest request) {
        return ApiResponse.success(resources.setEnabled(AREA, mapId, id, request.getRequestURI().endsWith("/enable")));
    }

    @DeleteMapping("/maps/{mapId}/areas/{id}")
    ApiResponse<Void> deleteAREA(@PathVariable String mapId, @PathVariable String id) {
        resources.delete(AREA, mapId, id);
        return ApiResponse.success(null);
    }

    @PostMapping("/points")
    ApiResponse<Map<String, Object>> createPOINT(@RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(POINT, null, null, body));
    }

    @GetMapping("/points")
    ApiResponse<PageResult<Map<String, Object>>> listPOINT(@RequestParam(required = false) String mapId,
            @RequestParam(required = false) Integer pageNum, @RequestParam(required = false) Integer pageSize) {
        return ApiResponse.success(resources.list(POINT, mapId, PageRequest.of(pageNum, pageSize)));
    }

    @GetMapping("/points/{id}")
    ApiResponse<Map<String, Object>> getPOINT(@PathVariable String id) {
        return ApiResponse.success(resources.get(POINT, null, id));
    }

    @PutMapping("/points/{id}")
    ApiResponse<Map<String, Object>> editPOINT(@PathVariable String id, @RequestBody JsonNode body) {
        return ApiResponse.success(resources.save(POINT, null, id, body));
    }

    @PostMapping({"/points/{id}/enable", "/points/{id}/disable"})
    ApiResponse<Map<String, Object>> changePOINT(@PathVariable String id, HttpServletRequest request) {
        return ApiResponse.success(resources.setEnabled(POINT, null, id, request.getRequestURI().endsWith("/enable")));
    }

    @DeleteMapping("/points/{id}")
    ApiResponse<Void> deletePOINT(@PathVariable String id) {
        resources.delete(POINT, null, id);
        return ApiResponse.success(null);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResponse<Void>> rejected(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(ApiResponse.error(error.getStatusCode().value()));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ApiResponse<Void>> conflict() {
        return ResponseEntity.status(409).body(ApiResponse.error(409));
    }
}
