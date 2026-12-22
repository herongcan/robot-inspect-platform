package com.robot.inspect.common.web;

public record ApiResponse<T>(int code, String message, T data, String traceId) {
    public static <T> ApiResponse<T> success(T data) {
        return new ApiResponse<>(200, "success", data, RequestTraceFilter.currentId());
    }

    public static ApiResponse<Void> error(int code) {
        String message = switch (code) {
            case 400 -> "Invalid request";
            case 401 -> "Authentication required";
            case 403 -> "Access denied";
            case 404 -> "Resource not found";
            case 409 -> "State conflict";
            case 422 -> "Business rule not satisfied";
            case 429 -> "Too many requests";
            case 500 -> "Internal server error";
            default -> throw new IllegalArgumentException("Unsupported error code");
        };
        return new ApiResponse<>(code, message, null, RequestTraceFilter.currentId());
    }
}
