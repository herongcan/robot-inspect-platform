package com.robot.inspect.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import static com.robot.inspect.common.security.Role.ADMIN;
import static com.robot.inspect.common.security.Role.OPERATOR;
import static com.robot.inspect.common.security.Role.VIEWER;
import static org.junit.jupiter.api.Assertions.*;

class SecurityRulesTest {
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final UserSecurity admin = new UserSecurity("user-1", true, 7, Set.of(ADMIN));

    @Test
    void bcryptUsesIndependentSaltAndRejectsWrongPassword() {
        String input = UUID.randomUUID().toString();
        String hash = passwords.encode(input);
        assertTrue(hash.startsWith("$2"));
        assertNotEquals(hash, passwords.encode(input));
        assertTrue(passwords.matches(input, hash));
        assertFalse(passwords.matches(input + "!", hash));
        assertFalse(passwords.matches(input, null));
        assertFalse(passwords.matches(null, hash));
    }

    @Test
    void countsCodePointsNotUtf16UnitsAndRejectsBrokenUnicode() {
        String seven = "🤖".repeat(7);
        String eight = seven + "巡";
        assertThrows(IllegalArgumentException.class, () -> passwords.encode(seven));
        assertThrows(IllegalArgumentException.class, () -> passwords.encode(eight + '\uD800'));
        assertTrue(passwords.matches(eight, passwords.encode(eight)));
    }

    @Test
    void bcryptByteLimitAppliesToEnrollmentAndVerification() {
        String boundary = "巡".repeat(24);
        String hash = passwords.encode(boundary);
        assertTrue(passwords.matches(boundary, hash));
        assertFalse(passwords.matches(boundary + "x", hash));
        assertThrows(IllegalArgumentException.class, () -> passwords.encode(boundary + "x"));
    }

    @ParameterizedTest
    @EnumSource(Permission.class)
    void grantsOnlyContractPermissionsAndCombinesRoles(Permission permission) {
        UserSecurity viewer = new UserSecurity("user-2", true, 0, Set.of(VIEWER));
        UserSecurity operator = new UserSecurity("user-3", true, 0, Set.of(OPERATOR));
        UserSecurity both = new UserSecurity("user-4", true, 0, Set.of(OPERATOR, VIEWER));
        boolean operational = Set.of(Permission.QUERY, Permission.CONTROL_TASK, Permission.TRIGGER_PLAN,
                Permission.ISSUE_COMMAND, Permission.HANDLE_ALARM).contains(permission);
        assertTrue(admin.allows(permission));
        assertEquals(permission == Permission.QUERY, viewer.allows(permission));
        assertEquals(operational, operator.allows(permission));
        assertEquals(operational, both.allows(permission));
        assertTrue(both.change(true, Set.of(VIEWER, ADMIN), false, 1).allows(permission));
        assertFalse(admin.change(false, Set.of(ADMIN), false, 2).allows(permission));
    }

    @Test
    void lastEnabledAdminCannotBeDisabledOrDemoted() {
        assertThrows(IllegalStateException.class, () -> admin.change(false, Set.of(ADMIN), false, 1));
        assertThrows(IllegalStateException.class, () -> admin.change(true, Set.of(OPERATOR), false, 1));
        assertThrows(IllegalStateException.class, () -> admin.change(true, Set.of(VIEWER), false, 0));
        assertFalse(admin.change(true, Set.of(OPERATOR), false, 2).allows(Permission.MANAGE_USERS));
        assertTrue(admin.change(true, Set.of(ADMIN, VIEWER), false, 1).allows(Permission.MANAGE_USERS));
    }

    @Test
    void securityVersionChangesOncePerEffectiveChangeAndNeverRewinds() {
        assertEquals(admin, admin.change(true, Set.of(ADMIN), false, 1));
        assertEquals(8, admin.change(true, Set.of(ADMIN), true, 1).securityVersion());
        UserSecurity disabled = admin.change(false, Set.of(VIEWER), true, 2);
        assertEquals(8, disabled.securityVersion());
        assertEquals(9, disabled.change(true, Set.of(VIEWER), false, 1).securityVersion());
        assertEquals(8, admin.change(true, Set.of(OPERATOR), false, 2).securityVersion());
    }

    @Test
    void roleSnapshotIsImmutableAndInvalidStateIsRejected() {
        Set<Role> roles = EnumSet.of(VIEWER);
        UserSecurity user = new UserSecurity("user-2", true, 0, roles);
        roles.add(ADMIN);
        assertFalse(user.allows(Permission.MANAGE_DEVICES));
        assertThrows(UnsupportedOperationException.class, () -> user.roles().add(ADMIN));
        assertThrows(IllegalArgumentException.class, () -> Role.fromCode("UNKNOWN"));
        assertEquals(VIEWER, Role.fromCode("VIEWER"));
        assertThrows(IllegalArgumentException.class, () -> new UserSecurity(" ", true, 0, roles));
        assertThrows(IllegalArgumentException.class, () -> new UserSecurity("user-2", true, -1, roles));
        assertThrows(IllegalArgumentException.class, () -> admin.change(true, Set.of(), false, 1));
    }
}
