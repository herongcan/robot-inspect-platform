package com.robot.inspect.user.application;

import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.security.UserSecurityQuery;

import java.time.Instant;
import java.util.Optional;

public interface UserRepository extends UserSecurityQuery {
    record Credentials(String userId, String passwordHash, boolean enabled, long securityVersion) {
        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    record Profile(String username, UserSecurity security) {
        @Override
        public String toString() {
            return "Profile[redacted]";
        }
    }

    Optional<Credentials> findCredentials(String username);

    Optional<Profile> findProfile(String userId);

    @Override
    default Optional<UserSecurity> findByUserId(String userId) {
        return findProfile(userId).map(Profile::security);
    }

    boolean insertInitialAdmin(String userId, String username, String passwordHash);

    boolean recordLogin(String userId, long securityVersion, Instant loginTime);
}
