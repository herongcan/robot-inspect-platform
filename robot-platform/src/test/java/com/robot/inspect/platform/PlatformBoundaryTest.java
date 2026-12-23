package com.robot.inspect.platform;

import org.junit.jupiter.api.Test;
import com.robot.inspect.user.mysql.UserMapper;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@AutoConfigureMockMvc
class PlatformBoundaryTest {
    @MockitoBean UserMapper mapper;
    @MockitoBean org.springframework.jdbc.core.JdbcTemplate jdbc;
    @MockitoBean PlatformTransactionManager transactions;
    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        String key = java.util.HexFormat.of().formatHex(new java.security.SecureRandom().generateSeed(32));
        registry.add("ROBOT_JWT_SECRET", () -> key);
    }

    @Autowired MockMvc http;

    @Test
    void healthIsPublicButMetricsAndApiAreNot() throws Exception {
        http.perform(get("/actuator/health")).andExpect(status().isOk());
        http.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        http.perform(get("/api/v1/devices")).andExpect(status().isUnauthorized());
    }

    @Test
    void anonymousRequestsUseApiEnvelope() throws Exception {
        String previous = null;
        for (var request : java.util.List.of(get("/api/v1/devices"), post("/api/v1/devices"))) {
            var response = http.perform(request.header("X-Trace-Id", "untrusted-input")
                    .header("Authorization", "Bearer invalid-private-value"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(header().exists("X-Trace-Id"))
                .andReturn().getResponse();
            String id = response.getHeader("X-Trace-Id");
            assertNotEquals(previous, id);
            assertTrue(response.getContentAsString().contains(id));
            assertFalse(response.getContentAsString().contains("untrusted-input"));
            assertFalse(response.getContentAsString().contains("invalid-private-value"));
            previous = id;
        }
    }
}
