package com.robot.inspect.common.security;

import java.util.Set;

public record UserSecurity(String userId, boolean enabled, long securityVersion, Set<Role> roles) {
    public UserSecurity {
        if (userId == null || userId.isBlank() || securityVersion < 0 || roles == null || roles.isEmpty()) {
            throw new IllegalArgumentException("Invalid user security state");
        }
        roles = Set.copyOf(roles);
    }

    public boolean allows(Permission permission) {
        return enabled && permission.grantedTo(roles);
    }

    public UserSecurity change(boolean nextEnabled, Set<Role> nextRoles, boolean passwordChanged,
                               long enabledAdminCountBeforeChange) {
        UserSecurity next = new UserSecurity(userId, nextEnabled, securityVersion, nextRoles);
        if (enabled && roles.contains(Role.ADMIN) && (!nextEnabled || !next.roles.contains(Role.ADMIN))
                && enabledAdminCountBeforeChange <= 1) {
            throw new IllegalStateException("Cannot remove the last enabled administrator");
        }
        if (!passwordChanged && equals(next)) {
            return this;
        }
        return new UserSecurity(userId, nextEnabled, Math.incrementExact(securityVersion), next.roles);
    }
}
