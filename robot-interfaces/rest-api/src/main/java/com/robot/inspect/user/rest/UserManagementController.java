package com.robot.inspect.user.rest;

import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.ApiResponse;
import com.robot.inspect.common.web.PageRequest;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit.Action;
import com.robot.inspect.user.application.UserManagementException;
import com.robot.inspect.user.application.UserManagementService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.Authentication;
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

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;

@RestController
@RequestMapping("/api/v1/users")
public final class UserManagementController {
    private final UserManagementService service;

    public UserManagementController(UserManagementService service) {
        this.service = service;
    }

    record Create(String username, String password, Set<String> roles) {
        @Override
        public String toString() {
            return "Create[redacted]";
        }
    }

    record Edit(String username, String password) {
        @Override
        public String toString() {
            return "Edit[redacted]";
        }
    }

    record Assign(Set<String> roles) {}

    @PostMapping
    ApiResponse<UserManagementService.View> create(Authentication auth, @RequestBody Create body) {
        return write(auth, null, Action.CREATE_USER, user -> {
            if (body == null) {
                throw new IllegalArgumentException("Invalid request");
            }
            return service.create(user, trace(), body.username(), body.password(), roles(body.roles()));
        });
    }

    @PutMapping("/{id}")
    ApiResponse<UserManagementService.View> edit(Authentication auth, @PathVariable String id,
                                                 @RequestBody Edit body) {
        return write(auth, id, Action.EDIT_USER, user -> {
            if (body == null) {
                throw new IllegalArgumentException("Invalid request");
            }
            return service.edit(user, trace(), id, body.username(), body.password());
        });
    }

    @GetMapping
    ApiResponse<UserManagementService.Page> list(@RequestParam(required = false) Integer pageNum,
                                                 @RequestParam(required = false) Integer pageSize) {
        var page = PageRequest.of(pageNum, pageSize);
        return ApiResponse.success(service.list(page.pageNum(), page.pageSize()));
    }

    @PostMapping("/{id}/{action:enable|disable}")
    ApiResponse<UserManagementService.View> setEnabled(Authentication auth, @PathVariable String id,
                                                       @PathVariable String action) {
        boolean enabled = "enable".equals(action);
        return write(auth, id, enabled ? Action.ENABLE_USER : Action.DISABLE_USER,
                user -> service.enabled(user, trace(), id, enabled));
    }

    @PostMapping("/{id}/assign-role")
    ApiResponse<UserManagementService.View> assign(Authentication auth, @PathVariable String id,
                                                   @RequestBody Assign body) {
        return write(auth, id, Action.ASSIGN_ROLE, user -> {
            if (body == null) {
                throw new IllegalArgumentException("Invalid request");
            }
            return service.assign(user, trace(), id, roles(body.roles()));
        });
    }

    private Set<Role> roles(Set<String> names) {
        if (names == null || names.contains(null)) {
            throw new IllegalArgumentException("Invalid roles");
        }
        var result = EnumSet.noneOf(Role.class);
        names.forEach(name -> result.add(Role.valueOf(name)));
        return result;
    }

    private ApiResponse<UserManagementService.View> write(Authentication auth, String id, Action action,
                                                          Function<UserSecurity, UserManagementService.View> work) {
        UserSecurity actor = auth != null && auth.getPrincipal() instanceof UserSecurity user ? user : null;
        try {
            if (actor == null) {
                throw new UserManagementException(UserManagementException.Kind.UNAUTHENTICATED);
            }
            return ApiResponse.success(work.apply(actor));
        } catch (RuntimeException failure) {
            service.recordRejected(actor, trace(), id, action, failure);
            throw failure;
        }
    }

    private String trace() {
        return RequestTraceFilter.currentId();
    }

    @ExceptionHandler(UserManagementException.class)
    ResponseEntity<ApiResponse<Void>> rejected(UserManagementException error) {
        int code = switch (error.kind()) {
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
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

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<ApiResponse<Void>> duplicate() {
        return ResponseEntity.status(409).body(ApiResponse.error(409));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiResponse<Void>> failed() {
        return ResponseEntity.internalServerError().body(ApiResponse.error(500));
    }
}
