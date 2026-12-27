package com.robot.inspect.websocket.api;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveHandshakeInterceptorTest {
    private static final String DEVICE = "rb-0123456789abcdef0123456789abcdef";

    @Test
    void acceptsOptionalExactDeviceFilterAndCopiesBearerToken() {
        var generated = handshake("?deviceId=" + DEVICE, "Bearer access-token");
        assertTrue(generated.accepted());
        assertEquals(200, generated.status());
        assertEquals("access-token", generated.attributes().get("accessToken"));
        assertEquals(DEVICE, generated.attributes().get("deviceId"));

        var broadcast = handshake(null, "Bearer access-token");
        assertTrue(broadcast.accepted());
        assertEquals("access-token", broadcast.attributes().get("accessToken"));
        assertFalse(broadcast.attributes().containsKey("deviceId"));
        assertNull(broadcast.attributes().get("deviceId"));
    }

    @Test
    void rejectsInvalidExtraOrDuplicateDeviceFiltersWithBadRequest() {
        for (String query : new String[]{
                "?deviceId=wrong",
                "?deviceId=" + DEVICE + "&deviceId=" + DEVICE,
                "?deviceId=" + DEVICE + "&unexpected=1",
                "?unexpected=1"}) {
            var generated = handshake(query, "Bearer access-token");
            assertFalse(generated.accepted(), query);
            assertEquals(400, generated.status(), query);
        }
    }

    @Test
    void rejectsMissingOrTooShortAuthorizationWithUnauthorized() {
        for (String header : new String[]{null, "1234567"}) {
            var generated = handshake(null, header);
            assertFalse(generated.accepted(), String.valueOf(header));
            assertEquals(401, generated.status(), String.valueOf(header));
        }
    }

    private Outgoing handshake(String query, String authorization) {
        var request = new MockHttpServletRequest("GET", "/api/v1/ws");
        if (query != null) request.setQueryString(query.startsWith("?") ? query.substring(1) : query);
        if (authorization != null) request.addHeader("Authorization", authorization);
        var response = new MockHttpServletResponse();
        var attributes = new LinkedHashMap<String, Object>();
        boolean accepted = new LiveHandshakeInterceptor().beforeHandshake(
                new ServletServerHttpRequest(request), new ServletServerHttpResponse(response), null, attributes);
        return new Outgoing(accepted, response.getStatus(), attributes);
    }

    private record Outgoing(boolean accepted, int status, Map<String, Object> attributes) {}
}
