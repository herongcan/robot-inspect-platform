package com.robot.inspect.user.mysql;

import com.robot.inspect.common.security.Role;
import com.robot.inspect.user.application.UserManagementException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UserManagementPersistenceTest {
    private final UserMapper mapper = mock(UserMapper.class);
    private final MySqlUserRepository repository = new MySqlUserRepository(mapper);

    @Test
    void readsCurrentRolesAndMetadataForManagedUsers() {
        when(mapper.findManagedUser("target-1")).thenReturn(List.of(
                new UserMapper.ManagedUserRow("target-1", "worker", "ENABLED", 7,
                        Instant.parse("2026-12-26T12:00:00Z"), "VIEWER"),
                new UserMapper.ManagedUserRow("target-1", "worker", "ENABLED", 7,
                        Instant.parse("2026-12-26T12:00:00Z"), "OPERATOR")));

        var state = repository.findById("target-1").orElseThrow();

        assertEquals("worker", state.username());
        assertTrue(state.enabled());
        assertEquals(7, state.securityVersion());
        assertEquals(Set.of(Role.VIEWER, Role.OPERATOR), state.roles());
        assertNotNull(state.lastLoginAt());
    }

    @Test
    void replaceRolesDeletesBindsAndUpdatesVersionInOnePortOperation() {
        when(mapper.deleteManagedUserRoles("target-1")).thenReturn(1);
        when(mapper.bindManagedRole("target-1", "OPERATOR")).thenReturn(1);
        when(mapper.bindManagedRole("target-1", "VIEWER")).thenReturn(1);
        when(mapper.updateManagedSecurityVersion("target-1", 8L)).thenReturn(1);

        repository.replaceRoles("target-1", Set.of(Role.VIEWER, Role.OPERATOR), 8L);

        var order = inOrder(mapper);
        order.verify(mapper).deleteManagedUserRoles("target-1");
        order.verify(mapper).bindManagedRole("target-1", "OPERATOR");
        order.verify(mapper).bindManagedRole("target-1", "VIEWER");
        order.verify(mapper).updateManagedSecurityVersion("target-1", 8L);
    }

    @Test
    void duplicateUsernameIsTranslatedToAnApplicationConflict() {
        when(mapper.insert(any(UserMapper.UserRow.class))).thenThrow(new DuplicateKeyException("duplicate"));

        var failure = assertThrows(UserManagementException.class,
                () -> repository.insert("target-1", "worker", "hash"));

        assertEquals(UserManagementException.Kind.CONFLICT, failure.kind());
    }

    @Test
    void emptyManagedProfileIsAbsentRatherThanAnException() {
        when(mapper.findManagedUser("missing")).thenReturn(List.of());
        assertEquals(Optional.empty(), repository.findById("missing"));
    }
}
