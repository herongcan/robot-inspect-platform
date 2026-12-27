package com.robot.inspect.user.rest;

import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import com.robot.inspect.common.web.RequestTraceFilter;
import com.robot.inspect.user.application.SecurityAudit.Action;
import com.robot.inspect.user.application.UserManagementException;
import com.robot.inspect.user.application.UserManagementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserManagementControllerTest {
    private static final UserSecurity ACTOR = new UserSecurity("admin-1", true, 3, Set.of(Role.ADMIN));
    private static final UserManagementService.View VIEW = new UserManagementService.View(
            "target-1", "worker", "ENABLED", Set.of(Role.VIEWER), Instant.parse("2026-12-26T12:00:00Z"));

    private final UserManagementService service = mock(UserManagementService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new UserManagementController(service))
                .addFilters(new RequestTraceFilter()).build();
    }

    @Test
    void createsUserAndMapsPageResponse() throws Exception {
        when(service.create(eq(ACTOR), anyString(), eq("worker"), eq("long-enough-password"),
                eq(Set.of(Role.VIEWER)))).thenReturn(VIEW);
        when(service.list(2, 1)).thenReturn(new UserManagementService.Page(3, List.of(VIEW)));

        mvc.perform(post("/api/v1/users").with(principal())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"worker\",\"password\":\"long-enough-password\",\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value("target-1"))
                .andExpect(jsonPath("$.data.roles[0]").value("VIEWER"));

        mvc.perform(get("/api/v1/users?pageNum=2&pageSize=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records[0].username").value("worker"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("password"))));
    }

    @Test
    void mapsApplicationFailuresWithoutLeakingExceptions() throws Exception {
        when(service.create(any(), anyString(), anyString(), anyString(), anySet()))
                .thenThrow(new UserManagementException(UserManagementException.Kind.CONFLICT));

        mvc.perform(post("/api/v1/users").with(principal())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"worker\",\"password\":\"long-enough-password\",\"roles\":[\"VIEWER\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.data").value(nullValue()))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("long-enough-password"))));
        verify(service).recordRejected(eq(ACTOR), anyString(), isNull(), eq(Action.CREATE_USER),
                isA(UserManagementException.class));

        for (var mapping : List.of(
                new Object[]{UserManagementException.Kind.UNAUTHENTICATED, 401},
                new Object[]{UserManagementException.Kind.FORBIDDEN, 403},
                new Object[]{UserManagementException.Kind.NOT_FOUND, 404})) {
            reset(service);
            when(service.edit(any(), anyString(), anyString(), any(), any()))
                    .thenThrow(new UserManagementException((UserManagementException.Kind) mapping[0]));
            mvc.perform(put("/api/v1/users/target-1").with(principal())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"username\":\"renamed\"}"))
                    .andExpect(status().is((Integer) mapping[1]))
                    .andExpect(jsonPath("$.code").value(mapping[1]));
            verify(service).recordRejected(eq(ACTOR), anyString(), eq("target-1"), eq(Action.EDIT_USER), any());
        }
    }

    @Test
    void invalidRoleInputIsRejectedAndAuditedWithoutCallingTheUseCase() throws Exception {
        mvc.perform(post("/api/v1/users").with(principal())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"worker\",\"password\":\"long-enough-password\",\"roles\":[\"UNKNOWN\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        verify(service, never()).create(any(), anyString(), anyString(), anyString(), anySet());
        verify(service).recordRejected(eq(ACTOR), anyString(), isNull(), eq(Action.CREATE_USER),
                isA(IllegalArgumentException.class));
    }

    private static RequestPostProcessor principal() {
        Authentication authentication = new UsernamePasswordAuthenticationToken(ACTOR, null,
                List.of(() -> "ROLE_ADMIN"));
        return request -> {
            request.setUserPrincipal(authentication);
            return request;
        };
    }
}
