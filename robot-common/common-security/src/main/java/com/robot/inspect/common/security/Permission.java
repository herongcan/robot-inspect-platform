package com.robot.inspect.common.security;

import java.util.Set;

import static com.robot.inspect.common.security.Role.*;

public enum Permission {
    QUERY(ADMIN, OPERATOR, VIEWER),
    CONTROL_TASK(ADMIN, OPERATOR),
    TRIGGER_PLAN(ADMIN, OPERATOR),
    ISSUE_COMMAND(ADMIN, OPERATOR),
    HANDLE_ALARM(ADMIN, OPERATOR),
    MANAGE_USERS(ADMIN),
    MANAGE_DEVICES(ADMIN),
    MANAGE_CONFIGURATION(ADMIN);

    private final Set<Role> grantedTo;

    Permission(Role... roles) {
        this.grantedTo = Set.of(roles);
    }

    boolean grantedTo(Set<Role> roles) {
        return roles.stream().anyMatch(grantedTo::contains);
    }
}
