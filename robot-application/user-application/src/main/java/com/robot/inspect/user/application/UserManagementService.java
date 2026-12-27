package com.robot.inspect.user.application;

import com.robot.inspect.common.security.PasswordPolicy;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.robot.inspect.user.application.SecurityAudit.Action;
import static com.robot.inspect.user.application.SecurityAudit.Event;
import static com.robot.inspect.user.application.SecurityAudit.Outcome;
import static com.robot.inspect.user.application.SecurityAudit.Reason;
import static com.robot.inspect.user.application.SecurityAudit.Stage;
import static com.robot.inspect.user.application.SecurityAudit.Target;

public final class UserManagementService {
    private static final Log LOG = LogFactory.getLog(UserManagementService.class);

    public record View(String userId, String username, String status, Set<Role> roles, java.time.Instant lastLoginAt) {
        public View {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }
    }

    public record Page(long total, List<View> records) {
        public Page {
            records = List.copyOf(records);
        }
    }

    private final UserManagementRepository users;
    private final SecurityAudit audit;
    private final PasswordPolicy passwords;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public UserManagementService(UserManagementRepository users, SecurityAudit audit, PasswordPolicy passwords,
                                 PlatformTransactionManager transactions, Clock clock) {
        this.users = users;
        this.audit = audit;
        this.passwords = passwords;
        this.transaction = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    public Page list(int pageNum, int pageSize) {
        if (pageNum < 1 || pageSize < 1 || pageSize > 100) {
            throw new IllegalArgumentException("Invalid page number or page size");
        }
        long offset = (long) (pageNum - 1) * pageSize;
        List<View> records = users.listIds(pageSize, offset).stream()
                .map(this::view)
                .toList();
        return new Page(users.countUsers(), records);
    }

    public View create(UserSecurity actor, String trace, String username, String password, Set<Role> roles) {
        validateName(username);
        validateRoles(roles);
        String encoded = passwords.encode(password);
        return transaction.execute(status -> {
            lock(actor);
            String userId = UUID.randomUUID().toString();
            users.insert(userId, username, encoded);
            users.replaceRoles(userId, roles, 0L);
            success(actor, trace, userId, Action.CREATE_USER);
            return new View(userId, username, "ENABLED", roles, null);
        });
    }

    public View edit(UserSecurity actor, String trace, String userId, String username, String password) {
        if (username == null && password == null) {
            throw new IllegalArgumentException("No user change requested");
        }
        if (username != null) {
            validateName(username);
        }
        String encoded = password == null ? null : passwords.encode(password);
        return transaction.execute(status -> {
            lock(actor);
            var target = require(userId);
            long nextVersion = encoded == null ? target.securityVersion() : Math.incrementExact(target.securityVersion());
            users.updateIdentity(userId, username, encoded, nextVersion);
            success(actor, trace, userId, Action.EDIT_USER);
            return new View(userId, username == null ? target.username() : username,
                    target.enabled() ? "ENABLED" : "DISABLED", target.roles(), target.lastLoginAt());
        });
    }

    public View enabled(UserSecurity actor, String trace, String userId, boolean enabled) {
        return transaction.execute(status -> {
            lock(actor);
            var target = require(userId);
            Set<Role> roles = target.roles();
            long version = target.securityVersion();
            if (target.enabled() != enabled) {
                if (!enabled && target.roles().contains(Role.ADMIN) && users.countEnabledAdmins() <= 1) {
                    throw new UserManagementException(UserManagementException.Kind.CONFLICT);
                }
                version = Math.incrementExact(version);
                users.updateEnabled(userId, enabled, version);
            }
            success(actor, trace, userId, enabled ? Action.ENABLE_USER : Action.DISABLE_USER);
            return new View(userId, target.username(), enabled ? "ENABLED" : "DISABLED", roles, target.lastLoginAt());
        });
    }

    public View assign(UserSecurity actor, String trace, String userId, Set<Role> roles) {
        validateRoles(roles);
        Set<Role> nextRoles = Set.copyOf(roles);
        return transaction.execute(status -> {
            lock(actor);
            var target = require(userId);
            long version = target.securityVersion();
            if (!target.roles().equals(nextRoles)) {
                protectLastAdmin(target, nextRoles);
                version = Math.incrementExact(version);
                users.replaceRoles(userId, nextRoles, version);
            }
            success(actor, trace, userId, Action.ASSIGN_ROLE);
            return new View(userId, target.username(), target.enabled() ? "ENABLED" : "DISABLED",
                    nextRoles, target.lastLoginAt());
        });
    }

    public void recordRejected(UserSecurity actor, String trace, String userId, Action action, RuntimeException failure) {
        String targetId = userId != null && userId.matches("[A-Za-z0-9_:-]{1,64}") ? userId : null;
        Outcome outcome = Outcome.DENIED;
        Reason reason = Reason.FORBIDDEN;
        if (failure instanceof UserManagementException rejected) {
            switch (rejected.kind()) {
                case CONFLICT -> reason = Reason.CONFLICT;
                case UNAUTHENTICATED -> reason = Reason.UNAUTHENTICATED;
                case FORBIDDEN, NOT_FOUND -> reason = Reason.FORBIDDEN;
            }
        } else if (!(failure instanceof IllegalArgumentException)) {
            outcome = Outcome.FAILED;
            reason = Reason.INTERNAL_ERROR;
        }
        try {
            audit.append(new Event(UUID.randomUUID().toString(), Stage.RESULT, 1,
                    actor == null ? null : actor.userId(), Target.USER, targetId, action,
                    outcome, reason, trace, clock.instant()));
        } catch (RuntimeException unavailable) {
            LOG.warn("User management failure audit unavailable traceId=" + trace);
        }
    }

    private void lock(UserSecurity actor) {
        users.lockAdminRole();
        if (actor == null || !actor.enabled()) {
            throw new UserManagementException(UserManagementException.Kind.UNAUTHENTICATED);
        }
        var current = users.findById(actor.userId())
                .orElseThrow(() -> new UserManagementException(UserManagementException.Kind.UNAUTHENTICATED));
        if (!current.enabled() || current.securityVersion() != actor.securityVersion()) {
            throw new UserManagementException(UserManagementException.Kind.UNAUTHENTICATED);
        }
        if (!current.roles().contains(Role.ADMIN)) {
            throw new UserManagementException(UserManagementException.Kind.FORBIDDEN);
        }
    }

    private void protectLastAdmin(UserManagementRepository.UserState target, Set<Role> nextRoles) {
        if (target.enabled() && target.roles().contains(Role.ADMIN) && !nextRoles.contains(Role.ADMIN)
                && users.countEnabledAdmins() <= 1) {
            throw new UserManagementException(UserManagementException.Kind.CONFLICT);
        }
    }

    private UserManagementRepository.UserState require(String userId) {
        return users.findById(userId)
                .orElseThrow(() -> new UserManagementException(UserManagementException.Kind.NOT_FOUND));
    }

    private View view(String userId) {
        var state = require(userId);
        return new View(state.userId(), state.username(), state.enabled() ? "ENABLED" : "DISABLED",
                state.roles(), state.lastLoginAt());
    }

    private void success(UserSecurity actor, String trace, String userId, Action action) {
        audit.append(new Event(UUID.randomUUID().toString(), Stage.RESULT, 1, actor.userId(),
                Target.USER, userId, action, Outcome.SUCCESS, Reason.NONE, trace, clock.instant()));
    }

    private static void validateRoles(Set<Role> roles) {
        if (roles == null || roles.isEmpty() || roles.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("At least one valid role is required");
        }
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > 128
                || !name.equals(name.strip()) || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid username");
        }
    }
}
