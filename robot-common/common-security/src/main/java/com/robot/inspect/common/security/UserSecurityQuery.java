package com.robot.inspect.common.security;

import java.util.Optional;

@FunctionalInterface
public interface UserSecurityQuery {
    Optional<UserSecurity> findByUserId(String userId);
}
