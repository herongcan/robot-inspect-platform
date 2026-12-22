package com.robot.inspect.common.security;

public enum Role {
    ADMIN, OPERATOR, VIEWER;

    public static Role fromCode(String code) {
        for (Role role : values()) {
            if (role.name().equals(code)) {
                return role;
            }
        }
        throw new IllegalArgumentException("Unknown role");
    }
}
