package com.robot.inspect.gateway;

import com.sun.net.httpserver.BasicAuthenticator;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Component
@ConditionalOnProperty(name = "robot.gateway.metrics.enabled", havingValue = "true")
final class GatewayMetricsListener {
    private static final String PATH = "/actuator/prometheus";
    private final HttpServer server;

    GatewayMetricsListener(PrometheusMeterRegistry registry,
                           @Value("${robot.gateway.metrics.port:9082}") int port,
                           @Value("${robot.gateway.metrics.username:}") String username,
                           @Value("${robot.gateway.metrics.password:}") String password) throws IOException {
        if (username.isBlank() || username.indexOf(':') >= 0 || password.isBlank()) {
            throw new IllegalArgumentException("Independent gateway metrics credentials are required");
        }
        byte[] expectedUser = username.getBytes(StandardCharsets.UTF_8);
        byte[] expectedPassword = password.getBytes(StandardCharsets.UTF_8);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 8);
        server.createContext(PATH, exchange -> scrape(exchange, registry))
                .setAuthenticator(new BasicAuthenticator("gateway-metrics", StandardCharsets.UTF_8) {
                    @Override
                    public boolean checkCredentials(String candidate, String secret) {
                        return MessageDigest.isEqual(expectedUser, candidate.getBytes(StandardCharsets.UTF_8))
                                & MessageDigest.isEqual(expectedPassword, secret.getBytes(StandardCharsets.UTF_8));
                    }
                });
        server.start();
    }

    private static void scrape(HttpExchange exchange, PrometheusMeterRegistry registry) throws IOException {
        try (exchange) {
            if (!PATH.equals(exchange.getRequestURI().getRawPath())) {
                exchange.sendResponseHeaders(404, -1);
            } else if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
            } else {
                byte[] output = registry.scrape().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                exchange.sendResponseHeaders(200, output.length);
                exchange.getResponseBody().write(output);
            }
        }
    }

    @PreDestroy
    void stop() {
        server.stop(0);
    }
}
