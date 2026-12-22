package com.robot.inspect.device.rest;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.PageResult;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.device.DeviceModels.*;
import com.robot.inspect.device.DeviceService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/devices")
public class DeviceController {
    private static final JsonMapper INPUT = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();
    private final DeviceService devices;

    public DeviceController(DeviceService devices) {
        this.devices = devices;
    }

    @GetMapping
    public ApiResponse<PageResult<Profile>> list(@RequestParam(required = false) String deviceId,
                                                 @RequestParam(required = false) String deviceType,
                                                 @RequestParam(required = false) String mapId,
                                                 @RequestParam(required = false) String onlineStatus,
                                                 @RequestParam(required = false) Integer pageNum,
                                                 @RequestParam(required = false) Integer pageSize) {
        var page = PageRequest.of(pageNum, pageSize);
        var listing = devices.list(deviceId, deviceType, mapId, onlineStatus, page.offset(), page.pageSize());
        return ApiResponse.success(new PageResult<>(listing.total(), listing.records()));
    }

    @GetMapping("/{deviceId}")
    public ApiResponse<Profile> detail(@PathVariable String deviceId) {
        return ApiResponse.success(devices.detail(deviceId));
    }

    @PostMapping(consumes = "application/json")
    public ResponseEntity<ApiResponse<Delivery>> register(@RequestBody byte[] body,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication auth) {
        return delivery(devices.register(parse(body, Registration.class), key, actor(auth)));
    }

    @PutMapping(value = "/{deviceId}", consumes = "application/json")
    public ApiResponse<Profile> edit(@PathVariable String deviceId, @RequestBody byte[] body, Authentication auth) {
        return ApiResponse.success(devices.edit(deviceId, parse(body, Edit.class), actor(auth)));
    }

    @PostMapping("/{deviceId}/credential/rotate")
    public ResponseEntity<ApiResponse<Delivery>> rotate(@PathVariable String deviceId,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody(required = false) byte[] body, Authentication auth) {
        empty(body);
        return delivery(devices.rotate(deviceId, key, actor(auth)));
    }

    @PostMapping("/{deviceId}/credential/revoke")
    public ApiResponse<AccessView> revoke(@PathVariable String deviceId, @RequestBody(required = false) byte[] body,
                                          Authentication auth) {
        empty(body);
        return ApiResponse.success(devices.revoke(deviceId, actor(auth)));
    }

    @PostMapping("/{deviceId}/enable")
    public ApiResponse<AccessView> enable(@PathVariable String deviceId, @RequestBody(required = false) byte[] body,
                                          Authentication auth) {
        empty(body);
        return ApiResponse.success(devices.enable(deviceId, actor(auth)));
    }

    @PostMapping("/{deviceId}/disable")
    public ApiResponse<AccessView> disable(@PathVariable String deviceId, @RequestBody(required = false) byte[] body,
                                           Authentication auth) {
        empty(body);
        return ApiResponse.success(devices.disable(deviceId, actor(auth)));
    }

    private static Actor actor(Authentication auth) {
        return new Actor(((UserSecurity) auth.getPrincipal()).userId(), RequestTraceFilter.currentId());
    }

    private static ResponseEntity<ApiResponse<Delivery>> delivery(Delivery result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(result));
    }

    private record EmptyBody() {}

    private static void empty(byte[] body) {
        if (body != null) {
            parse(body, EmptyBody.class);
        }
    }

    private static <Body> Body parse(byte[] body, Class<Body> type) {
        try {
            Body input = INPUT.readValue(body, type);
            if (input == null) {
                throw new IllegalArgumentException();
            }
            return input;
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Invalid device request");
        }
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(Missing.class)
    ResponseEntity<ApiResponse<Void>> missing() {
        return ResponseEntity.status(404).body(ApiResponse.error(404));
    }

    @ExceptionHandler(Conflict.class)
    ResponseEntity<ApiResponse<Void>> conflict() {
        return ResponseEntity.status(409).body(ApiResponse.error(409));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
