package com.robot.inspect.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwsHeader;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;

public final class JwtAccessTokens {
    public static final Duration LIFETIME = Duration.ofHours(2);
    private static final String VERSION = "securityVersion";
    private static final int MIN_KEY_BYTES = 32;
    private final SecretKey key;
    private final String issuer;
    private final String audience;
    private final Clock clock;
    private final UserSecurityQuery users;
    private final JwtParser parser;

    public JwtAccessTokens(byte[] signingKey, String issuer, String audience, Clock clock, UserSecurityQuery users) {
        if (signingKey == null || signingKey.length < MIN_KEY_BYTES || issuer == null || issuer.isBlank()
                || audience == null || audience.isBlank()) {
            throw new IllegalArgumentException("Missing or invalid access token configuration");
        }
        this.key = new SecretKeySpec(signingKey, "HmacSHA256");
        this.issuer = issuer;
        this.audience = audience;
        this.clock = Objects.requireNonNull(clock);
        this.users = Objects.requireNonNull(users);
        this.parser = Jwts.parser().keyLocator(header -> {
            if (!(header instanceof JwsHeader) || !Jwts.SIG.HS256.getId().equals(header.getAlgorithm())) {
                throw rejected();
            }
            return key;
        }).requireIssuer(issuer).requireAudience(audience).clock(() -> Date.from(clock.instant())).build();
    }

    public String issue(String userId, long authenticatedVersion) {
        UserSecurity user = requireCurrent(userId, authenticatedVersion);
        Instant now = clock.instant();
        return Jwts.builder().issuer(issuer).audience().add(audience).and().subject(user.userId())
                .claim(VERSION, user.securityVersion()).issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(LIFETIME))).signWith(key, Jwts.SIG.HS256).compact();
    }

    public UserSecurity verify(String token) {
        Claims claims;
        try {
            claims = parser.parseSignedClaims(token).getPayload();
        } catch (JwtException | IllegalArgumentException exception) {
            throw rejected();
        }
        Object version = claims.get(VERSION);
        if (!(version instanceof Integer || version instanceof Long) || claims.getExpiration() == null
                || claims.getIssuedAt() == null || claims.getIssuedAt().toInstant().isAfter(clock.instant())) {
            throw rejected();
        }
        Instant expiresAt = claims.getExpiration().toInstant();
        requireUnexpired(expiresAt);
        UserSecurity current = requireCurrent(claims.getSubject(), ((Number) version).longValue());
        requireUnexpired(expiresAt);
        return current;
    }

    private void requireUnexpired(Instant expiresAt) {
        if (!clock.instant().isBefore(expiresAt)) {
            throw rejected();
        }
    }

    private UserSecurity requireCurrent(String userId, long version) {
        if (userId == null || userId.isBlank() || version < 0) {
            throw rejected();
        }
        Optional<UserSecurity> result;
        try {
            result = Objects.requireNonNull(users.findByUserId(userId));
        } catch (RuntimeException exception) {
            throw new IllegalStateException("User security lookup unavailable");
        }
        return result.filter(user -> user.enabled() && user.userId().equals(userId)
                && user.securityVersion() == version).orElseThrow(JwtAccessTokens::rejected);
    }

    private static SecurityException rejected() {
        return new SecurityException("Authentication failed");
    }
}
