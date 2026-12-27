package com.robot.inspect.user.application;

public final class UserManagementException extends RuntimeException {
    public enum Kind { UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT }

    private final Kind kind;

    public UserManagementException(Kind kind) {
        super(kind.name());
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
