package com.robot.inspect.platform;

import com.robot.inspect.common.mq.Uplink;
import org.springframework.boot.SpringApplication;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.Map;

final class TelemetryScenario {
    public static void main(String[] args) throws Exception {
        try (var context = SpringApplication.run(PlatformApplication.class,
                "--server.address=127.0.0.1", "--server.port=0")) {
            var store = context.getBean(com.robot.inspect.telemetry.application.TelemetryService.class);
            long start = Instant.now().minusSeconds(120).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
                    .toEpochMilli();
            String device = "rb-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
            var first = sample(device, start, 1, 40);
            var second = sample(device, start + 1000, 2, 80);
            store.accept(List.of(first, second));
            store.accept(List.of(first));
            if (store.latest(device, "battery").path("batteryLevel").asInt() != 80) {
                throw new AssertionError("Older telemetry overwrote latest");
            }
            if (store.history(device, "battery", start, start + 1000, null).size() != 1
                    || store.history(device, "battery", start, start + 2000, null).size() != 2
                    || store.history(device, "battery", start, start + 2000, 60).size() != 1
                    || store.history(device, "battery", start, start + 2000, 60).get(0).get(1).asInt() != 60) {
                throw new AssertionError("History bounds or deduplication failed");
            }
            var redis = context.getBean(org.springframework.data.redis.core.StringRedisTemplate.class);
            Long ttl = redis.getExpire("robot:telemetry:" + device + ":battery");
            if (ttl == null || ttl <= 0) {
                throw new AssertionError("Latest telemetry did not receive a TTL");
            }
            var rabbit = context.getBean(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
            var json = context.getBean(com.fasterxml.jackson.databind.ObjectMapper.class);
            var event = new Uplink("multi", device, "TELEMETRY", start+2000, 3, "trace", "1.0",
                    Map.of("x", 3, "y", 4, "theta", 0, "metric", "temperature", "value", 20, "unit", "C"),
                    "MQTT_VENDOR_B", 1, start+2000);
            rabbit.convertAndSend(Uplink.TELEMETRY, json.writeValueAsBytes(event));
            long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
            while (store.latest(device, "temperature").isNull() && System.nanoTime() < deadline) {
                Thread.sleep(100);
            }
            if (store.latest(device, "temperature").path("value").asInt() != 20
                    || store.history(device, "position", start, start+3000, null).size() != 1
                    || store.history(device, "temperature", start, start+3000, 60).size() != 1) {
                throw new AssertionError("RabbitMQ, position or environment query failed");
            }
            var jdbc = context.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            if (jdbc.queryForObject("SELECT COUNT(*) FROM normalized_uplink_receipt", Long.class) != 0) {
                throw new AssertionError("Telemetry store must not write samples to MySQL");
            }
            var server = (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) context;
            String root = "http://127.0.0.1:" + server.getWebServer().getPort() + "/api/v1";
            var http = java.net.http.HttpClient.newHttpClient();
            var login = java.net.http.HttpRequest.newBuilder(java.net.URI.create(root + "/auth/login"))
                    .header("Content-Type", "application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                            json.writeValueAsString(Map.of("username", System.getenv("ROBOT_ADMIN_USERNAME"),
                                    "password", System.getenv("ROBOT_ADMIN_PASSWORD"))))).build();
            var response = http.send(login, java.net.http.HttpResponse.BodyHandlers.ofString());
            String token = json.readTree(response.body()).path("data").path("accessToken").asText();
            String query = "/devices/" + device + "/telemetry";
            var anonymous = java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+query)).build();
            if (http.send(anonymous, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode() != 401) {
                throw new AssertionError("Telemetry query did not require login");
            }
            var latest = java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+query+"/latest"))
                    .header("Authorization", "Bearer " + token).build();
            var latestReply = http.send(latest, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (latestReply.statusCode() != 200
                    || json.readTree(latestReply.body()).path("data").path("batteryLevel").asInt() != 80) {
                throw new AssertionError("Authenticated Redis query failed");
            }
            var history = java.net.http.HttpRequest.newBuilder(java.net.URI.create(root+query+"/history?start="
                            + Instant.ofEpochMilli(start) + "&end=" + Instant.ofEpochMilli(start+2000)
                            + "&windowSeconds=60"))
                    .header("Authorization", "Bearer " + token).build();
            var historyReply = http.send(history, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (historyReply.statusCode() != 200 || json.readTree(historyReply.body()).path("data").size() != 1) {
                throw new AssertionError("Authenticated aggregate query failed");
            }
        }
    }

    private static Uplink sample(String device, long time, long sequence, int battery) {
        return new Uplink("sample-"+sequence, device, "TELEMETRY", time, sequence, "trace", "1.0",
                Map.of("batteryLevel", battery), "MQTT_VENDOR_A", 1, time);
    }
}
