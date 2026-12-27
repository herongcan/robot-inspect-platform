package com.robot.inspect.user.application;

import com.robot.inspect.common.security.PasswordPolicy;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.robot.inspect.user.application.SecurityAudit.Action.*;
import static com.robot.inspect.user.application.SecurityAudit.Outcome.*;
import static com.robot.inspect.user.application.SecurityAudit.Reason.*;
import static com.robot.inspect.user.application.SecurityAudit.Stage.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserManagementServiceTest {
    private static final String TRACE = "trace-user-1";
    private static final String USER_ID = "target-1";
    private static final String USERNAME = "worker";
    private static final UserSecurity ACTOR = new UserSecurity("admin-1", true, 3, Set.of(Role.ADMIN));
    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private final UserManagementRepository users = mock(UserManagementRepository.class);
    private final SecurityAudit audit = mock(SecurityAudit.class);
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private UserManagementService service;

    @BeforeEach
    void setUp() {
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        service = new UserManagementService(users, audit, passwords, transactions, clock);
    }

    @Test
    void assignRoleCommitsRolesVersionAndSuccessAuditInTheSameTransaction() {
        when(users.findById("admin-1")).thenReturn(Optional.of(state("admin-1", "admin", true, 3, Role.ADMIN)));
        when(users.findById(USER_ID)).thenReturn(Optional.of(state(USER_ID, USERNAME, true, 7, Role.ADMIN)));
        when(users.countEnabledAdmins()).thenReturn(2L);

        var view = service.assign(ACTOR, TRACE, USER_ID, Set.of(Role.VIEWER));

        assertEquals(Set.of(Role.VIEWER), view.roles());
        var event = ArgumentCaptor.forClass(SecurityAudit.Event.class);
        var order = inOrder(users, audit, transactions);
        order.verify(users).lockAdminRole();
        order.verify(users).replaceRoles(USER_ID, Set.of(Role.VIEWER), 8L);
        order.verify(audit).append(event.capture());
        order.verify(transactions).commit(any());
        assertEquals(ASSIGN_ROLE, event.getValue().action());
        assertEquals(SUCCESS, event.getValue().outcome());
        assertEquals("admin-1", event.getValue().actorId());
        assertEquals(USER_ID, event.getValue().targetId());
        assertEquals(TRACE, event.getValue().traceId());
    }

    @Test
    void successAuditFailureRollsBackRoleChangeAndDoesNotCommit() {
        when(users.findById("admin-1")).thenReturn(Optional.of(state("admin-1", "admin", true, 3, Role.ADMIN)));
        when(users.findById(USER_ID)).thenReturn(Optional.of(state(USER_ID, USERNAME, true, 7, Role.ADMIN)));
        when(users.countEnabledAdmins()).thenReturn(2L);
        doThrow(new IllegalStateException("audit unavailable")).when(audit).append(any());

        assertThrows(IllegalStateException.class,
                () -> service.assign(ACTOR, TRACE, USER_ID, Set.of(Role.VIEWER)));

        verify(users).replaceRoles(USER_ID, Set.of(Role.VIEWER), 8L);
        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void lastEnabledAdminCannotBeDisabledOrDemoted() {
        var soleAdmin = state("admin-1", "admin", true, 3, Role.ADMIN);
        when(users.findById("admin-1")).thenReturn(Optional.of(soleAdmin));
        when(users.countEnabledAdmins()).thenReturn(1L);

        var demote = assertThrows(UserManagementException.class,
                () -> service.assign(ACTOR, TRACE, "admin-1", Set.of(Role.VIEWER)));
        var disable = assertThrows(UserManagementException.class,
                () -> service.enabled(ACTOR, TRACE, "admin-1", false));

        assertEquals(UserManagementException.Kind.CONFLICT, demote.kind());
        assertEquals(UserManagementException.Kind.CONFLICT, disable.kind());
        verify(users, never()).replaceRoles(anyString(), anySet(), anyLong());
        verify(users, never()).updateEnabled(anyString(), anyBoolean(), anyLong());
        verify(transactions, times(2)).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void staleActorVersionIsRejectedBeforeMutation() {
        when(users.findById("admin-1")).thenReturn(Optional.of(state("admin-1", "admin", true, 2, Role.ADMIN)));

        var failure = assertThrows(UserManagementException.class,
                () -> service.create(ACTOR, TRACE, USERNAME, "long-enough-password", Set.of(Role.VIEWER)));

        assertEquals(UserManagementException.Kind.UNAUTHENTICATED, failure.kind());
        verify(users).lockAdminRole();
        verify(users, never()).insert(anyString(), anyString(), anyString());
        verify(transactions).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test
    void passwordEditBumpsSecurityVersionButUsernameOnlyDoesNot() {
        when(users.findById("admin-1")).thenReturn(Optional.of(state("admin-1", "admin", true, 3, Role.ADMIN)));
        when(users.findById(USER_ID)).thenReturn(Optional.of(state(USER_ID, USERNAME, true, 7, Role.VIEWER)));

        service.edit(ACTOR, TRACE, USER_ID, "renamed", "long-enough-password");

        var hash = ArgumentCaptor.forClass(String.class);
        verify(users).updateIdentity(eq(USER_ID), eq("renamed"), hash.capture(), eq(8L));
        assertNotEquals("long-enough-password", hash.getValue());
        assertTrue(passwords.matches("long-enough-password", hash.getValue()));

        reset(users);
        when(users.findById("admin-1")).thenReturn(Optional.of(state("admin-1", "admin", true, 3, Role.ADMIN)));
        when(users.findById(USER_ID)).thenReturn(Optional.of(state(USER_ID, USERNAME, true, 7, Role.VIEWER)));

        service.edit(ACTOR, TRACE, USER_ID, "renamed", null);

        verify(users).updateIdentity(USER_ID, "renamed", null, 7L);
    }

    @Test
    void createValidatesAndStoresAValidRoleSetInsideTheTransaction() {
        when(users.findById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            if ("admin-1".equals(id)) {
                return Optional.of(state("admin-1", "admin", true, 3, Role.ADMIN));
            }
            return Optional.of(state(id, USERNAME, true, 0, Role.VIEWER, Role.OPERATOR));
        });

        var view = service.create(ACTOR, TRACE, USERNAME, "long-enough-password", Set.of(Role.VIEWER, Role.OPERATOR));

        assertEquals(Set.of(Role.VIEWER, Role.OPERATOR), view.roles());
        verify(users).insert(anyString(), eq(USERNAME), anyString());
        verify(users).replaceRoles(anyString(), eq(Set.of(Role.VIEWER, Role.OPERATOR)), eq(0L));
        verify(transactions).commit(any());
    }

    @Test
    void rejectedAuditFailureNeverMasksTheOriginalFailure() {
        doThrow(new IllegalStateException("audit unavailable")).when(audit).append(any());

        assertDoesNotThrow(() -> service.recordRejected(ACTOR, TRACE, USER_ID, ASSIGN_ROLE,
                new UserManagementException(UserManagementException.Kind.CONFLICT)));

        var event = ArgumentCaptor.forClass(SecurityAudit.Event.class);
        verify(audit).append(event.capture());
        assertEquals(DENIED, event.getValue().outcome());
        assertEquals(CONFLICT, event.getValue().reason());
    }

    private static UserManagementRepository.UserState state(String id, String username, boolean enabled,
                                                             long version, Role... roles) {
        return new UserManagementRepository.UserState(id, username, enabled, version, NOW.minusSeconds(60), Set.of(roles));
    }
}
