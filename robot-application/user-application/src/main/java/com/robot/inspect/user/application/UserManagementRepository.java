package com.robot.inspect.user.application;

import com.robot.inspect.common.security.Role;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface UserManagementRepository {
    record UserState(String userId, String username, boolean enabled, long securityVersion,
                     Instant lastLoginAt, Set<Role> roles) {
        public UserState {
            roles = roles == null ? Set.of() : Set.copyOf(roles);
        }
    }

    Optional<UserState> findById(String userId);

    void lockAdminRole();

    long countEnabledAdmins();

    List<String> listIds(int limit, long offset);

    long countUsers();

    void insert(String userId, String username, String passwordHash);

    void updateIdentity(String userId, String username, String passwordHash, long securityVersion);

    void updateEnabled(String userId, boolean enabled, long securityVersion);

    void replaceRoles(String userId, Set<Role> roles, long securityVersion);
}
