package com.robot.inspect.websocket.api;

import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

final class LiveHandshakeInterceptor implements HandshakeInterceptor {
    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler handler, Map<String, Object> attributes) {
        var params = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams();
        var ids = params.get("deviceId");
        if (params.size() > (ids == null ? 0 : 1) || (ids != null && (ids.size() != 1
                || ids.getFirst() == null || !ids.getFirst().matches("rb-[0-9a-f]{32}")))) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        String header = request.getHeaders().getFirst("Authorization");
        if (header == null || header.length() <= 7) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        attributes.put("accessToken", header.substring(7));
        if (ids != null) {
            attributes.put("deviceId", ids.getFirst());
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler handler, Exception error) {
    }
}
