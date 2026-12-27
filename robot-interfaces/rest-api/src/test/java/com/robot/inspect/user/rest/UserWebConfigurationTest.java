package com.robot.inspect.user.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.security.*;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserAuthService;
import com.robot.inspect.user.application.UserManagementService;
import com.robot.inspect.user.application.UserRepository;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserWebConfigurationTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Mvc {}

    @RestController
    static class TestEndpoints {
        @GetMapping({"/actuator/health", "/actuator/prometheus", "/api/v1/other"})
        String probe() {
            return "reached";
        }
    }

    private final AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
    private final UserRepository users = mock(UserRepository.class);
    private final SecurityAudit audit = mock(SecurityAudit.class);
    private final UserManagementService management = mock(UserManagementService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneOffset.UTC);
    private final byte[] key = io.jsonwebtoken.Jwts.SIG.HS256.key().build().getEncoded();
    private final JwtAccessTokens tokens = new JwtAccessTokens(key, "platform", "api", clock, users);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var auth = new UserAuthService(users, audit, new PasswordPolicy(), tokens, transactions, clock);
        context.setServletContext(new MockServletContext());
        context.addBeanFactoryPostProcessor(factory -> {
            factory.registerSingleton("authService", auth);
            factory.registerSingleton("userManagementService", management);
            factory.registerSingleton("tokens", tokens);
            factory.registerSingleton("errors", new ApiErrorWriter(new ObjectMapper()));
        });
        context.register(Mvc.class, TestEndpoints.class, UserWebConfiguration.class);
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(new RequestTraceFilter(),
                context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    private String bearer(Role role) {
        var principal = new UserSecurity("user-1", true, 3, Set.of(role));
        when(users.findByUserId("user-1")).thenReturn(Optional.of(principal));
        when(users.findProfile("user-1")).thenReturn(Optional.of(new UserRepository.Profile("user", principal)));
        return "Bearer " + tokens.issue("user-1", 3);
    }

    @ParameterizedTest
    @EnumSource(Role.class)
    void meRequiresBearerAndOnlyAdminCanReadMetrics(Role role) throws Exception {
        String auth = bearer(role);
        var request = mvc.perform(get("/api/v1/auth/me").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.roles[0]").value(role.name())).andReturn();
        assertNull(request.getRequest().getSession(false));
        mvc.perform(get("/actuator/prometheus").header("Authorization", auth).header("X-Role", "ADMIN"))
                .andExpect(status().is(role == Role.ADMIN ? 200 : 403));
        mvc.perform(get("/api/v1/other").header("Authorization", auth)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
        verify(audit, atLeastOnce()).append(argThat(event -> event.reason() == SecurityAudit.Reason.FORBIDDEN
                && "user-1".equals(event.actorId())));
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void publicExceptionsAreExactAndDenialsSurviveAuditFailure() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/auth/login").contentType("application/json").content("{}"))
                .andExpect(status().isBadRequest());
        doThrow(new IllegalStateException("audit unavailable")).when(audit).append(any());
        mvc.perform(get("/api/v1/auth/login")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health/details")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Basic invalid"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
        mvc.perform(get("/actuator/prometheus").header("Authorization", bearer(Role.VIEWER)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        verify(audit, times(4)).append(any());
    }

    @Test
    void malformedExpiredAndDisabledAreRejectedAndLookupFailureDoesNotLeak() throws Exception {
        String valid = bearer(Role.ADMIN);
        var past = new JwtAccessTokens(key, "platform", "api", Clock.offset(clock, JwtAccessTokens.LIFETIME.negated()), users);
        String expired = "Bearer " + past.issue("user-1", 3);
        mvc.perform(get("/api/v1/auth/me").header("Authorization", expired)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", valid, valid)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer invalid")).andExpect(status().isUnauthorized());
        var disabled = new UserSecurity("user-1", false, 3, Set.of(Role.ADMIN));
        when(users.findByUserId("user-1")).thenReturn(Optional.of(disabled)).thenThrow(new IllegalStateException(valid));
        mvc.perform(get("/api/v1/auth/me").header("Authorization", valid)).andExpect(status().isUnauthorized());
        var response = mvc.perform(get("/api/v1/auth/me").header("Authorization", valid))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.traceId").isNotEmpty()).andReturn();
        assertFalse(response.getResponse().getContentAsString().contains(valid));
        verify(audit, times(4)).append(argThat(event -> event.reason() == SecurityAudit.Reason.UNAUTHENTICATED));
    }
}
