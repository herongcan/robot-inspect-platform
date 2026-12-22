package com.robot.inspect.user.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.security.*;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserAuthService;
import com.robot.inspect.user.application.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthFlowTest {
    private final UserRepository users = mock(UserRepository.class);
    private final SecurityAudit audit = mock(SecurityAudit.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ObjectMapper json = new ObjectMapper();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC);
    private final UserSecurity user = new UserSecurity("user-1", true, 4, Set.of(Role.ADMIN));
    private final String username = "operator-test";
    private final String password = UUID.randomUUID().toString();
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final String hash = passwords.encode(password);
    private final JwtAccessTokens tokens = new JwtAccessTokens(io.jsonwebtoken.Jwts.SIG.HS256.key().build().getEncoded(),
            "test-platform", "test-api", clock, users);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(users.findCredentials(username)).thenReturn(Optional.of(new UserRepository.Credentials("user-1", hash, true, 4)));
        when(users.recordLogin("user-1", 4, clock.instant())).thenReturn(true);
        when(users.findByUserId("user-1")).thenReturn(Optional.of(user));
        when(users.findProfile("user-1")).thenReturn(Optional.of(new UserRepository.Profile(username, user)));
        var service = new UserAuthService(users, audit, passwords, tokens, transactions, clock);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(service)).addFilters(new RequestTraceFilter()).build();
    }

    private ResultActions login(String name, String input) throws Exception {
        return mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", name, "password", input))));
    }

    @Test
    void loginAuditsWithResponseTraceAndMeUsesVerifiedIdentityOnly() throws Exception {
        var result = login(username, password).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.tokenType").value("Bearer")).andExpect(jsonPath("$.data.expiresIn").value(7200))
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist()).andReturn().getResponse();
        var body = json.readTree(result.getContentAsString());
        String token = body.at("/data/accessToken").textValue();
        var event = ArgumentCaptor.forClass(SecurityAudit.Event.class);
        var order = inOrder(users, audit, transactions);
        order.verify(users).recordLogin("user-1", 4, clock.instant());
        order.verify(audit).append(event.capture());
        order.verify(transactions).commit(any());
        assertEquals(SecurityAudit.Outcome.SUCCESS, event.getValue().outcome());
        assertEquals(result.getHeader("X-Trace-Id"), event.getValue().traceId());
        assertEquals(body.get("traceId").textValue(), event.getValue().traceId());
        assertFalse(event.getValue().toString().contains(token));
        var principal = UsernamePasswordAuthenticationToken.authenticated(tokens.verify(token), null, List.of());
        mvc.perform(get("/api/v1/auth/me").param("userId", "other").principal(principal))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.userId").value("user-1"))
                .andExpect(jsonPath("$.data.username").value(username)).andExpect(jsonPath("$.data.status").value("ENABLED"))
                .andExpect(jsonPath("$.data.roles[0]").value("ADMIN"))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist()).andExpect(jsonPath("$.data.securityVersion").doesNotExist());
    }

    @Test
    void badCredentialsAndDisabledAccountsNeverUpdateLastLoginOrDiscloseInputs() throws Exception {
        login("nobody", password).andExpect(status().isUnauthorized());
        login(username, password + "!").andExpect(status().isUnauthorized());
        when(users.findCredentials(username)).thenReturn(Optional.of(new UserRepository.Credentials("user-1", hash, false, 4)));
        login(username, password).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
        verify(users, never()).recordLogin(any(), anyLong(), any());
        var events = ArgumentCaptor.forClass(SecurityAudit.Event.class);
        verify(audit, times(3)).append(events.capture());
        for (var event : events.getAllValues()) {
            assertNull(event.actorId());
            assertEquals(SecurityAudit.Outcome.DENIED, event.outcome());
            assertFalse(event.toString().contains(username));
            assertFalse(event.toString().contains(password));
            assertFalse(event.toString().contains(hash));
        }
    }

    @Test
    void stalePasswordSnapshotRollsBackBeforeIndependentFailureAudit() throws Exception {
        when(users.recordLogin(anyString(), anyLong(), any())).thenReturn(false);
        login(username, password).andExpect(status().isUnauthorized());
        var order = inOrder(transactions, audit);
        order.verify(transactions).rollback(any());
        order.verify(audit).append(argThat(event -> event.outcome() == SecurityAudit.Outcome.DENIED));
        order.verify(transactions).commit(any());
        verify(users, never()).findByUserId(any());
    }

    @Test
    void auditFailureCannotGrantAccessOrExposeUpstreamErrors() throws Exception {
        doThrow(new IllegalStateException(password)).when(audit).append(any());
        var response = login(username, password).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value(500)).andExpect(jsonPath("$.data").isEmpty()).andReturn().getResponse();
        assertFalse(response.getContentAsString().contains(password));
        verify(transactions, atLeastOnce()).rollback(any());
        verify(transactions, never()).commit(any());
        login("nobody", password).andExpect(status().isUnauthorized());
    }

    @Test
    void missingOrStalePrincipalCannotReadProfile() throws Exception {
        mvc.perform(get("/api/v1/auth/me").header("X-User-Id", "user-1")).andExpect(status().isUnauthorized());
        var stale = new UserSecurity("user-1", true, 3, Set.of(Role.ADMIN));
        var principal = UsernamePasswordAuthenticationToken.authenticated(stale, null, List.of());
        mvc.perform(get("/api/v1/auth/me").principal(principal)).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidJsonAndMissingFieldsDoNotReachCredentialLookup() throws Exception {
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(400));
        login(" ", password).andExpect(status().isBadRequest());
        verify(users, never()).findCredentials(any());
    }
}
