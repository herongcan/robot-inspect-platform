package com.robot.inspect.common.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.charset.StandardCharsets;

public final class PasswordPolicy {
    private static final int MIN_CODE_POINTS = 8;
    private static final int MAX_UTF8_BYTES = 72;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public String encode(String password) {
        if (!valid(password)) {
            throw new IllegalArgumentException("Password must contain at least 8 Unicode code points and at most 72 UTF-8 bytes");
        }
        return encoder.encode(password);
    }

    public boolean matches(String password, String hash) {
        return valid(password) && hash != null && encoder.matches(password, hash);
    }

    private static boolean valid(String password) {
        return password != null && password.length() <= MAX_UTF8_BYTES
                && password.codePointCount(0, password.length()) >= MIN_CODE_POINTS
                && StandardCharsets.UTF_8.newEncoder().canEncode(password)
                && password.getBytes(StandardCharsets.UTF_8).length <= MAX_UTF8_BYTES;
    }
}
