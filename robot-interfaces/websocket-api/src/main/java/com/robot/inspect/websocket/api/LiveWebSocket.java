package com.robot.inspect.websocket.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.robot.inspect.common.live.LiveEvent;
import com.robot.inspect.common.security.JwtAccessTokens;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.websocket.Session;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class LiveWebSocket extends TextWebSocketHandler {
    private final JwtAccessTokens tokens;
    private final ObjectMapper json;
    private final Semaphore slots;
    private final int buffer;
    private final Counter overloaded;
    private final ConcurrentHashMap<String, Client> clients = new ConcurrentHashMap<>();

    LiveWebSocket(JwtAccessTokens tokens, ObjectMapper json, MeterRegistry metrics,
                  int maxSessions, int buffer) {
        if (maxSessions < 1 || buffer < 1 || buffer > 256) {
            throw new IllegalArgumentException("Invalid live capacity");
        }
        this.tokens = tokens;
        this.json = json;
        this.slots = new Semaphore(maxSessions);
        this.buffer = buffer;
        this.overloaded = metrics.counter("robot.websocket.overloaded");
        metrics.gauge("robot.websocket.connections", clients, ConcurrentHashMap::size);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws IOException {
        if (!slots.tryAcquire()) {
            socket.close(CloseStatus.SERVICE_OVERLOAD);
            return;
        }
        if (socket instanceof NativeWebSocketSession nativeSocket) {
            Session transport = nativeSocket.getNativeSession(Session.class);
            if (transport != null) {
                transport.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", 2000L);
            }
        }
        socket.setTextMessageSizeLimit(1024);
        var client = new Client(socket);
        clients.put(socket.getId(), client);
        Thread.startVirtualThread(client::send);
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        var client = clients.get(socket.getId());
        if (client != null) {
            client.stop(CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        var client = clients.get(socket.getId());
        if (client != null) {
            client.stop(status);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable error) {
        var client = clients.get(socket.getId());
        if (client != null) {
            client.stop(CloseStatus.SERVER_ERROR);
        }
    }

    public void push(LiveEvent event) throws IOException {
        if (clients.isEmpty()) {
            return;
        }
        var bytes = json.writeValueAsBytes(event);
        if (bytes.length > 65536) {
            return;
        }
        var message = new TextMessage(bytes);
        for (var client : clients.values()) {
            if ((client.device == null || client.device.equals(event.deviceId()))
                    && !client.closed.get() && !client.queue.offer(message)) {
                overloaded.increment();
                client.stop(CloseStatus.SERVICE_OVERLOAD);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        List.copyOf(clients.values()).forEach(client -> client.stop(CloseStatus.GOING_AWAY));
    }

    private final class Client {
        private final WebSocketSession socket;
        private final String device;
        private final String token;
        private final ArrayBlockingQueue<TextMessage> queue = new ArrayBlockingQueue<>(buffer);
        private final AtomicBoolean closed = new AtomicBoolean();

        Client(WebSocketSession socket) {
            this.socket = socket;
            this.device = (String) socket.getAttributes().get("deviceId");
            this.token = (String) socket.getAttributes().remove("accessToken");
        }

        void send() {
            CloseStatus code = CloseStatus.NORMAL;
            try {
                while (!closed.get() && socket.isOpen()) {
                    var message = queue.poll(500, TimeUnit.MILLISECONDS);
                    tokens.verify(token);
                    if (message != null && !closed.get()) {
                        socket.sendMessage(message);
                    }
                }
            } catch (SecurityException denied) {
                code = CloseStatus.POLICY_VIOLATION;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException unavailable) {
                code = CloseStatus.SERVER_ERROR;
            } finally {
                stop(code);
                slots.release();
            }
        }

        void stop(CloseStatus status) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            clients.remove(socket.getId(), this);
            queue.clear();
            Thread.startVirtualThread(() -> {
                try {
                    if (socket.isOpen()) {
                        socket.close(status);
                    }
                } catch (IOException ignored) {
                    LoggerFactory.getLogger(LiveWebSocket.class).debug("Live socket close failed");
                }
            });
        }
    }
}
