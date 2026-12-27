package com.robot.inspect.device.rest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.security.*;
import com.robot.inspect.common.web.ApiErrorWriter;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.device.DeviceModels.*;
import com.robot.inspect.device.DeviceService;
import com.robot.inspect.user.application.SecurityAudit;
import com.robot.inspect.user.application.UserAuthService;
import com.robot.inspect.user.application.UserManagementService;
import com.robot.inspect.user.application.UserRepository;
import com.robot.inspect.user.rest.UserWebConfiguration;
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
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeviceControllerTest {
    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Mvc {}

    private static final String ROOT = "/api/v1/devices";
    private static final String ID = "rb-" + "b".repeat(32);
    private final DeviceService service = mock(DeviceService.class);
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
            factory.registerSingleton("devices", service);
            factory.registerSingleton("authService", auth);
            factory.registerSingleton("userManagementService", management);
            factory.registerSingleton("tokens", tokens);
            factory.registerSingleton("errors", new ApiErrorWriter(new ObjectMapper()));
        });
        context.register(Mvc.class, DeviceController.class, UserWebConfiguration.class);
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
    void readsRequireBearerAndWritesRequireAdmin(Role role) throws Exception {
        String token = bearer(role);
        when(service.list(null, null, null, null, 0, 20)).thenReturn(new Listing(0, List.of()));
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT).header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get(ROOT + "/" + ID).header("Authorization", token)).andExpect(status().isOk());
        mvc.perform(post(ROOT + "/" + ID + "/commands").header("Authorization", token))
                .andExpect(status().is(role == Role.VIEWER ? 403 : 404));
        if (role != Role.ADMIN) {
            for (String suffix : List.of("", "/" + ID + "/disable", "/" + ID + "/enable",
                    "/" + ID + "/credential/revoke", "/" + ID + "/credential/rotate")) {
                mvc.perform(post(ROOT + suffix).header("Authorization", token)).andExpect(status().isForbidden());
            }
            mvc.perform(put(ROOT + "/" + ID).header("Authorization", token)).andExpect(status().isForbidden());
            verify(service).list(null, null, null, null, 0, 20);
            verify(service).detail(ID);
            verifyNoMoreInteractions(service);
        }
    }

    @Test
    void rejectsReservedFieldsAndDoesNotCacheDelivery() throws Exception {
        String token = bearer(Role.ADMIN);
        String input = """
                {"deviceName":"robot","deviceType":"bot","manufacturer":"maker","model":"m",
                 "protocolType":"MQTT_VENDOR_A","protocolVersion":"1.0"}
                """.trim();
        mvc.perform(post(ROOT).header("Authorization", token).header("Idempotency-Key", "key")
                .contentType("application/json").content(input.replace("{", "{\"deviceId\":\"platform\",")))
                .andExpect(status().isBadRequest());
        mvc.perform(put(ROOT + "/" + ID).header("Authorization", token).contentType("application/json")
                .content("{\"version\":1,\"deviceName\":\"robot\",\"enabled\":true}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
        when(service.register(any(), eq("key"), any())).thenReturn(new Delivery(ID, "single-use", 1));
        mvc.perform(post(ROOT).header("Authorization", token).header("Idempotency-Key", "key")
                .contentType("application/json").content(input)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.deviceSecret").value("single-use"));
    }
}
