package com.robot.inspect.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class WebContractTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void pageAndEnvelope() throws Exception {
        assertEquals(0, PageRequest.of(null, null).offset());
        assertEquals(20, PageRequest.of(null, null).pageSize());
        assertEquals(214748364600L, PageRequest.of(Integer.MAX_VALUE, 100).offset());
        assertThrows(IllegalArgumentException.class, () -> PageRequest.of(0, 10));
        assertThrows(IllegalArgumentException.class, () -> PageRequest.of(1, 101));
        assertThrows(IllegalArgumentException.class, () -> PageRequest.of(1, 0));
        var list = new ArrayList<>(List.of("one"));
        var page = new PageResult<>(2, list);
        list.clear();
        assertEquals(List.of("one"), page.records());
        assertThrows(UnsupportedOperationException.class, () -> page.records().clear());
        new RequestTraceFilter().doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (req,res) -> {
            var node = json.valueToTree(ApiResponse.success(page));
            assertEquals(4, node.size());
            assertEquals(200, node.path("code").intValue());
            assertEquals("success", node.path("message").asText());
            assertEquals(2, node.at("/data/total").longValue());
            assertEquals("one", node.at("/data/records/0").asText());
            assertEquals(MDC.get("traceId"), node.path("traceId").textValue());
        });
    }

    @Test
    void traceIsScopedEvenOnFailure() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Trace-Id","untrusted-input");
        var response = new MockHttpServletResponse();
        try (var ignored = MDC.putCloseable("traceId", "previous")) {
            assertThrows(IOException.class, () -> new RequestTraceFilter().doFilter(request,response,(req,res) -> {
                String id = response.getHeader("X-Trace-Id");
                assertNotNull(id);
                assertNotEquals("untrusted-input", id);
                assertNotEquals("previous", id);
                assertEquals(id, MDC.get("traceId"));
                throw new IOException();
            }));
            assertEquals("previous", MDC.get("traceId"));
        }
    }

    @Test
    void safeErrorBody() throws Exception {
        var errors = new ApiErrorWriter(json);
        for (int code : List.of(400,401,403,404,409,422,429,500)) {
            var response = new MockHttpServletResponse();
            new RequestTraceFilter().doFilter(new MockHttpServletRequest(), response,
                (req,res) -> errors.write(response, code));
            var body=json.readTree(response.getContentAsByteArray());
            assertEquals(code, response.getStatus());
            assertEquals(code, body.path("code").asInt());
            assertTrue(body.path("data").isNull());
            assertEquals(response.getHeader("X-Trace-Id"), body.get("traceId").asText());
            assertFalse(body.has("exception"));
            assertFalse(body.has("stackTrace"));
            assertEquals(4, body.size());
            assertNull(MDC.get("traceId"));
        }
    }
}
