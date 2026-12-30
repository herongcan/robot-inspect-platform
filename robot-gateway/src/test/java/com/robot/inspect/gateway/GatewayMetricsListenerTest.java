package com.robot.inspect.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(properties = {"robot.gateway.metrics.enabled=true", "robot.gateway.metrics.username=collector",
        "robot.gateway.metrics.password=fixture-metrics-secret"})
@AutoConfigureObservability
class GatewayMetricsListenerTest {
    private static final int PORT = availablePort();

    @DynamicPropertySource
    static void managementPort(DynamicPropertyRegistry properties) {
        properties.add("robot.gateway.metrics.port", () -> PORT);
    }

    @Test
    void loopbackListenerRequiresItsOwnCredentialAndServesMetrics() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var uri = URI.create("http://127.0.0.1:" + PORT + "/actuator/prometheus");
            assertEquals(401, client.send(HttpRequest.newBuilder(uri).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(401, scrape(client, uri, "collector:wrong").statusCode());
            var response = scrape(client, uri, "collector:fixture-metrics-secret");
            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("jvm_threads_live_threads"));
            assertEquals(404, scrape(client, uri.resolve("/actuator/prometheus/extra"),
                    "collector:fixture-metrics-secret").statusCode());
        }
    }

    private HttpResponse<String> scrape(HttpClient client, URI uri, String credential) throws Exception {
        String token = Base64.getEncoder().encodeToString(credential.getBytes(StandardCharsets.UTF_8));
        return client.send(HttpRequest.newBuilder(uri).header("Authorization", "Basic " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static int availablePort() {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException unavailable) {
            throw new ExceptionInInitializerError(unavailable);
        }
    }
}
