package com.robot.inspect.user.application;

import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.PasswordPolicy;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

import static com.robot.inspect.user.application.SecurityAudit.*;

public final class UserAuthService {
    private static final Log LOG = LogFactory.getLog(UserAuthService.class);
    private final String missingUserHash;
    private final UserRepository users;
    private final SecurityAudit audit;
    private final PasswordPolicy passwords;
    private final JwtAccessTokens tokens;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public UserAuthService(UserRepository users, SecurityAudit audit, PasswordPolicy passwords,
                           JwtAccessTokens tokens, PlatformTransactionManager transactions, Clock clock) {
        this.users = users;
        this.audit = audit;
        this.passwords = passwords;
        this.missingUserHash = passwords.encode(UUID.randomUUID().toString());
        this.tokens = tokens;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactions);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record AccessToken(String accessToken, String tokenType, long expiresIn) {
        @Override
        public String toString() {
            return "AccessToken[redacted]";
        }
    }

    public record CurrentUser(String userId, String username, String status, Set<Role> roles) {
        @Override
        public String toString() {
            return "CurrentUser[redacted]";
        }
    }

    public AccessToken login(String username, String password, String traceId) {
        String operationId = UUID.randomUUID().toString();
        try {
            var account = users.findCredentials(username);
            String hash = account.map(UserRepository.Credentials::passwordHash).orElse(missingUserHash);
            if (!passwords.matches(password, hash) || account.isEmpty() || !account.get().enabled()) {
                throw new SecurityException("Authentication failed");
            }
            var credentials = account.get();
            return transaction.execute(status -> {
                String userId = credentials.userId();
                long version = credentials.securityVersion();
                if (!users.recordLogin(userId, version, clock.instant())) {
                    throw new SecurityException("Authentication failed");
                }
                String token = tokens.issue(userId, version);
                audit.append(new Event(operationId, Stage.RESULT, 1, userId, Target.USER, userId,
                        Action.LOGIN, Outcome.SUCCESS, Reason.NONE, traceId, clock.instant()));
                return new AccessToken(token, "Bearer", JwtAccessTokens.LIFETIME.toSeconds());
            });
        } catch (SecurityException denied) {
            recordFailure(operationId, Action.LOGIN, null, Reason.BAD_CREDENTIALS, traceId);
            throw denied;
        } catch (RuntimeException failure) {
            recordFailure(operationId, Action.LOGIN, null, Reason.INTERNAL_ERROR, traceId);
            throw new IllegalStateException("Login unavailable");
        }
    }

    public CurrentUser me(UserSecurity principal) {
        if (principal == null || !principal.enabled()) {
            throw new SecurityException("Authentication required");
        }
        var profile = users.findProfile(principal.userId()).filter(item -> principal.equals(item.security()))
                .orElseThrow(() -> new SecurityException("Authentication required"));
        return new CurrentUser(principal.userId(), profile.username(), "ENABLED", principal.roles());
    }

    public void recordAccessFailure(String actorId, Reason reason, String traceId) {
        Action action = reason == Reason.FORBIDDEN ? Action.AUTHORIZE : Action.AUTHENTICATE;
        recordFailure(UUID.randomUUID().toString(), action, actorId, reason, traceId);
    }

    private void recordFailure(String operationId, Action action, String actorId, Reason reason, String traceId) {
        Target target = action == Action.LOGIN ? Target.USER : Target.API;
        Outcome outcome = reason == Reason.INTERNAL_ERROR || reason == Reason.UNAVAILABLE ? Outcome.FAILED : Outcome.DENIED;
        try {
            transaction.executeWithoutResult(status -> audit.append(new Event(operationId, Stage.RESULT, 1,
                    actorId, target, null, action, outcome, reason, traceId, clock.instant())));
        } catch (RuntimeException auditFailure) {
            LOG.error("Security audit unavailable, operationId=" + operationId);
        }
    }

    public boolean initializeAdminFromEnvironment() {
        return initializeAdmin(System.getenv("ROBOT_ADMIN_USERNAME"), System.getenv("ROBOT_ADMIN_PASSWORD"));
    }

    public boolean initializeAdmin(String username, String password) {
        if (username == null && password == null) {
            return false;
        }
        if (username == null || username.isBlank() || username.codePointCount(0, username.length()) > 128
                || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Invalid administrator configuration");
        }
        String hash = passwords.encode(password);
        String userId = UUID.randomUUID().toString();
        return transaction.execute(status -> {
            if (!users.insertInitialAdmin(userId, username, hash)) {
                return false;
            }
            audit.append(new Event(UUID.randomUUID().toString(), Stage.RESULT, 1, null, Target.USER, userId,
                    Action.BOOTSTRAP_ADMIN, Outcome.SUCCESS, Reason.NONE, UUID.randomUUID().toString(), clock.instant()));
            return true;
        });
    }
}
