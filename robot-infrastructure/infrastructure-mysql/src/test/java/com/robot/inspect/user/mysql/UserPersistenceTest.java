package com.robot.inspect.user.mysql;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.PasswordPolicy;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserAuthService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserPersistenceTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final MySqlUserRepository repository = new MySqlUserRepository(mapper);
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final String username = "operator-test";
    private final String password = UUID.randomUUID().toString();

    private UserAuthService service() {
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var tokens = new JwtAccessTokens(io.jsonwebtoken.Jwts.SIG.HS256.key().build().getEncoded(),
                "test-platform", "test-api", Clock.systemUTC(), repository);
        return new UserAuthService(repository, repository, passwords, tokens, transactions, Clock.systemUTC());
    }

    @Test
    void migrationAndMybatisBindingsMatchSecurityContract() throws Exception {
        String migration = Files.readString(Path.of("../../deploy/mysql/migration/V3__user_security_audit.sql"));
        assertTrue(migration.contains("security_version BIGINT NOT NULL DEFAULT 0"));
        assertTrue(migration.contains("UNIQUE (operation_id, stage, attempt)"));
        assertFalse(migration.contains("password"));
        var configuration = new MybatisConfiguration();
        configuration.addMapper(UserMapper.class);
        for (String method : List.of("insert", "lockAdminRole", "findProfile", "recordLogin", "appendAudit",
                "listManagedUserIds", "countUsers", "findManagedUser", "deleteManagedUserRoles",
                "bindManagedRole", "updateManagedUser", "updateManagedEnabled", "updateManagedSecurityVersion",
                "countEnabledAdmins")) {
            assertTrue(configuration.hasStatement(UserMapper.class.getName() + "." + method), method);
        }
    }

    @Test
    void bootstrapNeverCreatesDefaultPasswordOrPromotesExistingAccount() {
        var auth = service();
        assertFalse(auth.initializeAdmin(null, null));
        assertThrows(IllegalArgumentException.class, () -> auth.initializeAdmin(username, null));
        assertThrows(IllegalArgumentException.class, () -> auth.initializeAdmin(username, "short"));
        verifyNoInteractions(mapper);
        when(mapper.lockAdminRole()).thenReturn(5L);
        when(mapper.anyAdminOrName(5L, username)).thenReturn(true);
        assertFalse(auth.initializeAdmin(username, password));
        verify(mapper, never()).insert(any(UserMapper.UserRow.class));
        verify(mapper, never()).bindAdmin(anyString(), anyLong());
    }

    @Test
    void bootstrapLocksBeforeCheckingAndBindsOnlyNewUserWithBcrypt() {
        var auth = service();
        when(mapper.lockAdminRole()).thenReturn(5L);
        when(mapper.anyAdminOrName(5L, username)).thenReturn(false, true);
        when(mapper.insert(any(UserMapper.UserRow.class))).thenReturn(1);
        when(mapper.bindAdmin(anyString(), eq(5L))).thenReturn(1);
        when(mapper.appendAudit(any())).thenReturn(1);
        assertTrue(auth.initializeAdmin(username, password));
        assertFalse(auth.initializeAdmin(username, password));
        var row = ArgumentCaptor.forClass(UserMapper.UserRow.class);
        var order = inOrder(mapper, transactions);
        order.verify(mapper).lockAdminRole();
        order.verify(mapper).anyAdminOrName(5L, username);
        order.verify(mapper).insert(row.capture());
        order.verify(mapper).bindAdmin(row.getValue().userId, 5L);
        order.verify(mapper).appendAudit(any());
        order.verify(transactions).commit(any());
        verify(mapper).insert(any(UserMapper.UserRow.class));
        assertTrue(passwords.matches(password, row.getValue().passwordHash));
        assertEquals("ENABLED", row.getValue().status);
    }

    @Test
    void bootstrapCannotCommitIfRoleOrAuditWriteFails() {
        var auth = service();
        when(mapper.lockAdminRole()).thenReturn(5L);
        when(mapper.insert(any(UserMapper.UserRow.class))).thenReturn(1);
        when(mapper.bindAdmin(anyString(), eq(5L))).thenReturn(0, 1);
        when(mapper.appendAudit(any())).thenThrow(new IllegalStateException());
        assertThrows(IllegalStateException.class, () -> auth.initializeAdmin(username, password));
        assertThrows(IllegalStateException.class, () -> auth.initializeAdmin(username, password));
        verify(transactions, times(2)).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void queryUsesCurrentRolesAndRejectsInvalidRecords() {
        var operator = new UserMapper.ProfileRow("user-1", username, "ENABLED", 8, "OPERATOR");
        var viewer = new UserMapper.ProfileRow("user-1", username, "ENABLED", 8, "VIEWER");
        var bad = new UserMapper.ProfileRow("user-1", username, "ENABLED", 8, "UNKNOWN");
        when(mapper.findProfile("user-1")).thenReturn(List.of(operator, viewer)).thenReturn(List.of())
                .thenReturn(List.of(bad));
        var user = repository.findByUserId("user-1").orElseThrow();
        assertEquals(Set.of(Role.OPERATOR, Role.VIEWER), user.roles());
        assertEquals(8, user.securityVersion());
        assertTrue(repository.findByUserId("user-1").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> repository.findByUserId("user-1"));
    }

    @Test
    void onlyIdenticalAuditReplayIsIdempotent() {
        var event = new SecurityAudit.Event(UUID.randomUUID().toString(), SecurityAudit.Stage.RESULT, 1,
                null, SecurityAudit.Target.USER, null, SecurityAudit.Action.LOGIN, SecurityAudit.Outcome.DENIED,
                SecurityAudit.Reason.BAD_CREDENTIALS, UUID.randomUUID().toString(), Instant.now());
        when(mapper.appendAudit(event)).thenThrow(new DuplicateKeyException("duplicate"));
        when(mapper.sameAudit(event)).thenReturn(true, false);
        assertDoesNotThrow(() -> repository.append(event));
        assertThrows(IllegalStateException.class, () -> repository.append(event));
    }
}
