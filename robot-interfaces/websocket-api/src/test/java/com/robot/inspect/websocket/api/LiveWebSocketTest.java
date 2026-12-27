package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.security.JwtAccessTokens;
import com.robot.inspect.common.security.Role;
import com.robot.inspect.common.security.UserSecurity;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveWebSocketTest {
    private static final String DEVICE_A = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String DEVICE_B = "rb-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-26T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void rejectsInvalidCapacityBounds() {
        var tokens = tokens(new AtomicLong());
        var json = new ObjectMapper();
        var metrics = new SimpleMeterRegistry();
        assertThrows(IllegalArgumentException.class,
                () -> new LiveWebSocket(tokens, json, metrics, 0, 32));
        assertThrows(IllegalArgumentException.class,
                () -> new LiveWebSocket(tokens, json, metrics, 1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new LiveWebSocket(tokens, json, metrics, 1, 257));
    }

    @Test
    void enforcesMaximumSessionsWithoutDisturbingExistingClient() throws Exception {
        var sockets = sockets(new AtomicLong(), 1, 4);
        var first = new FakeSession("first", null, false);
        var second = new FakeSession("second", null, false);
        try {
            sockets.afterConnectionEstablished(first);
            sockets.afterConnectionEstablished(second);
            assertFalse(first.closed.isDone());
            assertEquals(CloseStatus.SERVICE_OVERLOAD, second.closed.get(2, TimeUnit.SECONDS));
        } finally {
            sockets.shutdown();
        }
    }

    @Test
    void filtersByDeviceAndDeliversBroadcast() throws Exception {
        var sockets = sockets(new AtomicLong(), 4, 4);
        var scoped = new FakeSession("scoped", DEVICE_A, false);
        var broad = new FakeSession("broad", null, false);
        try {
            connect(sockets, scoped);
            connect(sockets, broad);
            sockets.push(event("TELEMETRY", DEVICE_A, "a"));
            assertMessage(scoped, "TELEMETRY", DEVICE_A);
            assertMessage(broad, "TELEMETRY", DEVICE_A);
            sockets.push(event("STATUS", DEVICE_B, "b"));
            assertMessage(broad, "STATUS", DEVICE_B);
            assertNull(scoped.sent.poll(650, TimeUnit.MILLISECONDS));
        } finally {
            sockets.shutdown();
        }
    }

    @Test
    void overloadsOnlyTheSlowClientAndKeepsHealthyClientReceiving() throws Exception {
        var metrics = new SimpleMeterRegistry();
        var sockets = new LiveWebSocket(tokens(new AtomicLong()), new ObjectMapper(), metrics, 4, 1);
        var slow = new FakeSession("slow", DEVICE_A, true);
        var healthy = new FakeSession("healthy", DEVICE_A, false);
        try {
            connect(sockets, slow);
            connect(sockets, healthy);
            sockets.push(event("TELEMETRY", DEVICE_A, "one"));
            assertTrue(slow.sendEntered.await(2, TimeUnit.SECONDS));
            assertMessage(healthy, "TELEMETRY", DEVICE_A);

            sockets.push(event("TELEMETRY", DEVICE_A, "two"));
            assertMessage(healthy, "TELEMETRY", DEVICE_A);

            sockets.push(event("TELEMETRY", DEVICE_A, "three"));
            assertEquals(CloseStatus.SERVICE_OVERLOAD, slow.closed.get(2, TimeUnit.SECONDS));
            assertEquals(1.0, metrics.counter("robot.websocket.overloaded").count(), 0.0);
            assertMessage(healthy, "TELEMETRY", DEVICE_A);
            assertFalse(healthy.closed.isDone());
        } finally {
            slow.releaseSend.countDown();
            sockets.shutdown();
        }
    }

    @Test
    void closesWithPolicyViolationOnClientMessageOrRevocation() throws Exception {
        var version = new AtomicLong();
        var sockets = sockets(version, 2, 4);
        var sending = new FakeSession("sending", DEVICE_A, false);
        var revoked = new FakeSession("revoked", DEVICE_A, false);
        try {
            connect(sockets, sending);
            sockets.handleTextMessage(sending, new TextMessage("client-data"));
            assertEquals(CloseStatus.POLICY_VIOLATION, sending.closed.get(2, TimeUnit.SECONDS));

            connect(sockets, revoked);
            version.set(1);
            sockets.push(event("TELEMETRY", DEVICE_A, "after-revocation"));
            assertEquals(CloseStatus.POLICY_VIOLATION, revoked.closed.get(2, TimeUnit.SECONDS));
        } finally {
            sockets.shutdown();
        }
    }

    @Test
    void dropsOversizedMessagesAndClosesAllSessionsOnShutdown() throws Exception {
        var sockets = sockets(new AtomicLong(), 2, 4);
        var session = new FakeSession("large", DEVICE_A, false);
        try {
            connect(sockets, session);
            sockets.push(new LiveEvent("TELEMETRY", DEVICE_A, 1L,
                    Map.of("fixture", "x".repeat(70000))));
            assertNull(session.sent.poll(650, TimeUnit.MILLISECONDS));
            assertFalse(session.closed.isDone());
        } finally {
            sockets.shutdown();
        }
        assertEquals(CloseStatus.GOING_AWAY, session.closed.get(2, TimeUnit.SECONDS));
    }

    private static LiveWebSocket sockets(AtomicLong version, int maxSessions, int buffer) {
        return new LiveWebSocket(tokens(version), new ObjectMapper(), new SimpleMeterRegistry(), maxSessions, buffer);
    }

    private static JwtAccessTokens tokens(AtomicLong version) {
        return new JwtAccessTokens(new byte[32], "test-issuer", "test-audience", CLOCK,
                userId -> Optional.of(new UserSecurity(userId, true, version.get(), java.util.Set.of(Role.VIEWER))));
    }

    private static void connect(LiveWebSocket sockets, FakeSession session) throws IOException {
        sockets.afterConnectionEstablished(session);
    }

    private static LiveEvent event(String type, String device, String value) {
        return new LiveEvent(type, device, 1L, Map.of("value", value));
    }

    private static void assertMessage(FakeSession session, String type, String device) throws Exception {
        String message = session.sent.poll(2, TimeUnit.SECONDS);
        assertNotNull(message);
        assertTrue(message.contains("\"type\":\"" + type + "\""), message);
        assertTrue(message.contains("\"deviceId\":\"" + device + "\""), message);
    }

    private static final class FakeSession implements WebSocketSession {
        private final String id;
        private final Map<String, Object> attributes = new ConcurrentHashMap<>();
        private final BlockingQueue<String> sent = new LinkedBlockingQueue<>();
        private final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        private final boolean blockOnFirstSend;
        private final CountDownLatch sendEntered = new CountDownLatch(1);
        private final CountDownLatch releaseSend = new CountDownLatch(1);
        private final AtomicInteger sendCount = new AtomicInteger();
        private final HttpHeaders handshakeHeaders = new HttpHeaders();
        private volatile boolean open = true;
        private volatile int textMessageSizeLimit;

        private FakeSession(String id, String device, boolean blockOnFirstSend) {
            this.id = id;
            this.blockOnFirstSend = blockOnFirstSend;
            this.attributes.put("accessToken", tokens(new AtomicLong()).issue("viewer", 0));
            if (device != null) attributes.put("deviceId", device);
        }

        @Override public String getId() { return id; }
        @Override public URI getUri() { return URI.create("ws://localhost/api/v1/ws"); }
        @Override public HttpHeaders getHandshakeHeaders() { return handshakeHeaders; }
        @Override public Map<String, Object> getAttributes() { return attributes; }
        @Override public Principal getPrincipal() { return null; }
        @Override public InetSocketAddress getLocalAddress() { return null; }
        @Override public InetSocketAddress getRemoteAddress() { return null; }
        @Override public String getAcceptedProtocol() { return null; }
        @Override public void setTextMessageSizeLimit(int messageSizeLimit) { textMessageSizeLimit = messageSizeLimit; }
        @Override public int getTextMessageSizeLimit() { return textMessageSizeLimit; }
        @Override public void setBinaryMessageSizeLimit(int messageSizeLimit) {}
        @Override public int getBinaryMessageSizeLimit() { return 0; }
        @Override public List<WebSocketExtension> getExtensions() { return List.of(); }

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            if (blockOnFirstSend && sendCount.incrementAndGet() == 1) {
                sendEntered.countDown();
                try {
                    if (!releaseSend.await(5, TimeUnit.SECONDS)) throw new IOException("slow send timed out");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("slow send interrupted", interrupted);
                }
            }
            Object payload = message.getPayload();
            sent.add(payload instanceof byte[] bytes
                    ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(payload));
        }

        @Override public boolean isOpen() { return open; }
        @Override public void close() {
            open = false;
            closed.complete(CloseStatus.NORMAL);
        }
        @Override public void close(CloseStatus status) {
            open = false;
            closed.complete(status);
        }
    }
}
