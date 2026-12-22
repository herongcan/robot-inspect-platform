package com.robot.inspect.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JwtAccessTokensTest {
    private static final Instant NOW = Instant.parse("2026-12-20T10:00:00Z");
    private static final String ISSUER = "test-platform";
    private static final String AUDIENCE = "test-api";
    private final SecretKey key = Jwts.SIG.HS256.key().build();
    private final AtomicInteger reads = new AtomicInteger();
    private UserSecurity current = new UserSecurity("user-1", true, 3, Set.of(Role.OPERATOR));
    private final UserSecurityQuery users = userId -> {
        reads.incrementAndGet();
        return Optional.ofNullable(current);
    };

    private JwtAccessTokens at(Instant instant) {
        return new JwtAccessTokens(key.getEncoded(), ISSUER, AUDIENCE, Clock.fixed(instant, ZoneOffset.UTC), users);
    }

    private JwtBuilder claims() {
        return Jwts.builder().issuer(ISSUER).audience().add(AUDIENCE).and().subject(current.userId())
                .issuedAt(Date.from(NOW)).expiration(Date.from(NOW.plusSeconds(7200)))
                .claim("securityVersion", current.securityVersion());
    }

    @Test
    void expiredTokenRejectedAtBoundary() {
        String token = at(NOW).issue(current.userId(), current.securityVersion());
        Instant expiry = NOW.plusSeconds(7200);
        assertEquals(current, at(expiry.minusMillis(1)).verify(token));
        int before = reads.get();
        assertThrows(SecurityException.class, () -> at(expiry).verify(token));
        assertEquals(before, reads.get());
    }

    @Test
    void tokenExpiringDuringLookupIsNotReturnedAsAuthenticated() {
        String token = at(NOW).issue(current.userId(), current.securityVersion());
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return Clock.fixed(instant(), zone);
            }

            @Override
            public Instant instant() {
                return reads.get() == 1 ? NOW : NOW.plusSeconds(7200);
            }
        };
        var service = new JwtAccessTokens(key.getEncoded(), ISSUER, AUDIENCE, clock, users);
        assertThrows(SecurityException.class, () -> service.verify(token));
        assertEquals(2, reads.get());
    }

    @Test
    void liveRolesAndDisabledFlagAreRecheckedEvenWhenVersionMatches() {
        var service = at(NOW);
        String token = service.issue(current.userId(), current.securityVersion());
        assertTrue(service.verify(token).allows(Permission.ISSUE_COMMAND));
        current = new UserSecurity(current.userId(), true, current.securityVersion(), Set.of(Role.VIEWER));
        assertFalse(service.verify(token).allows(Permission.ISSUE_COMMAND));
        current = new UserSecurity(current.userId(), false, current.securityVersion(), current.roles());
        assertThrows(SecurityException.class, () -> service.verify(token));
    }

    @Test
    void rejectsOtherAlgorithmsBeforeLookupEvenWithSameKeyBytes() {
        SecretKey other = Jwts.SIG.HS512.key().build();
        var service = new JwtAccessTokens(other.getEncoded(), ISSUER, AUDIENCE, Clock.fixed(NOW, ZoneOffset.UTC), users);
        String token = claims().signWith(other, Jwts.SIG.HS512).compact();
        assertThrows(SecurityException.class, () -> service.verify(token));
        assertEquals(0, reads.get());
    }

    @Test
    void rejectsIncompleteOrMistypedClaimsAndNeverTakesRolesFromJwt() {
        var service = at(NOW);
        for (String name : Set.of("sub", "exp", "iat", "securityVersion", "aud", "iss")) {
            String token = claims().claim(name, null).signWith(key).compact();
            assertThrows(SecurityException.class, () -> service.verify(token), name);
        }
        String badVersion = claims().claim("securityVersion", "3").signWith(key).compact();
        assertThrows(SecurityException.class, () -> service.verify(badVersion));
        String future = claims().issuedAt(Date.from(NOW.plusSeconds(1))).signWith(key).compact();
        assertThrows(SecurityException.class, () -> service.verify(future));
        assertEquals(0, reads.get());
        String token = claims().claim("roles", Set.of("ADMIN")).signWith(key).compact();
        assertFalse(service.verify(token).allows(Permission.MANAGE_USERS));
    }

    @Test
    void signedTokenHasOnlyRequiredClaimsAndTwoHourLifetime() {
        String token = at(NOW).issue(current.userId(), current.securityVersion());
        var signed = Jwts.parser().verifyWith(key).clock(() -> Date.from(NOW)).build().parseSignedClaims(token);
        assertEquals("HS256", signed.getHeader().getAlgorithm());
        Claims claims = signed.getPayload();
        assertEquals(Set.of("iss", "aud", "iat", "exp", "sub", "securityVersion"), claims.keySet());
        assertEquals(ISSUER, claims.getIssuer());
        assertEquals(Set.of(AUDIENCE), claims.getAudience());
        assertEquals(current.userId(), claims.getSubject());
        assertEquals(3L, claims.get("securityVersion", Long.class));
        assertEquals(NOW, claims.getIssuedAt().toInstant());
        assertEquals(NOW.plusSeconds(7200), claims.getExpiration().toInstant());
        assertEquals(current, at(NOW.plusSeconds(7199)).verify(token));
        assertThrows(SecurityException.class, () -> at(NOW.plusSeconds(7201)).verify(token));
    }

    @Test
    void signatureIssuerAudienceAndSyntaxAreCheckedBeforeUserLookup() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        JwtAccessTokens service = at(NOW);
        String token = service.issue(current.userId(), 3);
        int before = reads.get();
        var wrongKey = new JwtAccessTokens(Jwts.SIG.HS256.key().build().getEncoded(), ISSUER, AUDIENCE, clock, users);
        var wrongIssuer = new JwtAccessTokens(key.getEncoded(), "other", AUDIENCE, clock, users);
        var wrongAudience = new JwtAccessTokens(key.getEncoded(), ISSUER, "other", clock, users);
        assertThrows(SecurityException.class, () -> wrongKey.verify(token));
        assertThrows(SecurityException.class, () -> wrongIssuer.verify(token));
        assertThrows(SecurityException.class, () -> wrongAudience.verify(token));
        assertThrows(SecurityException.class, () -> service.verify(null));
        assertThrows(SecurityException.class, () -> service.verify(" "));
        assertThrows(SecurityException.class, () -> service.verify("not-a-jwt"));
        assertEquals(before, reads.get());
    }

    @Test
    void issueAndEveryVerificationRequireCurrentEnabledUserAndMatchingVersion() {
        JwtAccessTokens service = at(NOW);
        String token = service.issue("user-1", 3);
        assertEquals(current, service.verify(token));
        assertEquals(current, service.verify(token));
        assertEquals(3, reads.get());
        current = current.change(false, current.roles(), false, 1);
        assertThrows(SecurityException.class, () -> service.issue("user-1", 4));
        assertThrows(SecurityException.class, () -> service.verify(token));
        current = current.change(true, current.roles(), false, 1);
        assertThrows(SecurityException.class, () -> service.verify(token));
        assertThrows(SecurityException.class, () -> service.issue("user-1", 3));
        String renewed = service.issue("user-1", 5);
        current = current.change(true, Set.of(Role.VIEWER), false, 1);
        assertThrows(SecurityException.class, () -> service.verify(renewed));
        String viewer = service.issue("user-1", 6);
        assertFalse(service.verify(viewer).allows(Permission.ISSUE_COMMAND));
        current = current.change(true, current.roles(), true, 1);
        assertThrows(SecurityException.class, () -> service.verify(viewer));
    }

    @Test
    void mismatchedMissingOrUnavailableIdentityNeverGrantsAccess() {
        String token = at(NOW).issue("user-1", 3);
        current = new UserSecurity("other", true, 3, Set.of(Role.ADMIN));
        assertThrows(SecurityException.class, () -> at(NOW).verify(token));
        current = null;
        assertThrows(SecurityException.class, () -> at(NOW).verify(token));
        assertThrows(SecurityException.class, () -> at(NOW).issue("user-1", 3));
        var unavailable = new JwtAccessTokens(key.getEncoded(), ISSUER, AUDIENCE, Clock.fixed(NOW, ZoneOffset.UTC),
                userId -> { throw new IllegalStateException("sensitive upstream message"); });
        var error = assertThrows(IllegalStateException.class, () -> unavailable.verify(token));
        assertFalse(error.getMessage().contains("sensitive"));
        assertThrows(IllegalStateException.class, () -> unavailable.issue("user-1", 3));
    }

    @Test
    void invalidConfigurationNeverFallsBackToDefaults() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        assertThrows(IllegalArgumentException.class, () -> new JwtAccessTokens(null, ISSUER, AUDIENCE, clock, users));
        assertThrows(IllegalArgumentException.class, () -> new JwtAccessTokens(new byte[31], ISSUER, AUDIENCE, clock, users));
        assertThrows(IllegalArgumentException.class, () -> new JwtAccessTokens(key.getEncoded(), " ", AUDIENCE, clock, users));
        assertThrows(IllegalArgumentException.class, () -> new JwtAccessTokens(key.getEncoded(), ISSUER, "", clock, users));
    }
}
