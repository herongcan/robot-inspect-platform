package com.robot.inspect.user.rest;

import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit.Reason;
import com.robot.inspect.user.application.UserAuthService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
public final class AuthController {
    private final UserAuthService auth;

    public AuthController(UserAuthService auth) {
        this.auth = auth;
    }

    public record LoginRequest(String username, String password) {
        @Override
        public String toString() {
            return "LoginRequest[redacted]";
        }
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<UserAuthService.AccessToken>> login(@RequestBody LoginRequest request) {
        String username = request.username();
        if (username == null || username.isBlank() || username.codePointCount(0, username.length()) > 128
                || request.password() == null || request.password().isEmpty()) {
            throw new IllegalArgumentException("Invalid request");
        }
        var token = auth.login(username, request.password(), RequestTraceFilter.currentId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(token));
    }

    @GetMapping("/me")
    public ApiResponse<UserAuthService.CurrentUser> me(Authentication authentication) {
        try {
            if (authentication == null || !authentication.isAuthenticated()
                    || !(authentication.getPrincipal() instanceof UserSecurity user)) {
                throw new SecurityException("Authentication required");
            }
            return ApiResponse.success(auth.me(user));
        } catch (SecurityException denied) {
            auth.recordAccessFailure(null, Reason.UNAUTHENTICATED, RequestTraceFilter.currentId());
            throw denied;
        }
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, IllegalArgumentException.class})
    ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400));
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<ApiResponse<Void>> unauthenticated() {
        return ResponseEntity.status(401).body(ApiResponse.error(401));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiResponse<Void>> unavailable() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
