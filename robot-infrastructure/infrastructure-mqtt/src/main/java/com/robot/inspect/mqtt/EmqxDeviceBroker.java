package com.robot.inspect.mqtt;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.robot.inspect.common.device.DeviceBroker;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

public final class EmqxDeviceBroker implements DeviceBroker {
    private static final String USERS = "authentication/password_based:built_in_database/users";
    private static final String ACL = "authorization/sources/built_in_database/rules/users";
    private static final String CLIENTS = "clients/";
    private static final Pattern DEVICE_ID = Pattern.compile("rb-[0-9a-f]{32}");
    private static final List<String> UPSTREAM = List.of("heartbeat", "telemetry", "status", "event",
            "command/ack", "command/result");
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(2)).build();
    private final URI api;
    private final String username;
    private final String password;

    public EmqxDeviceBroker(URI baseUri, String username, String password) {
        if (baseUri == null || baseUri.getHost() == null || !("http".equals(baseUri.getScheme())
                || "https".equals(baseUri.getScheme())) || !Set.of("127.0.0.1", "localhost", "[::1]").contains(baseUri.getHost())
                || baseUri.getPort() == 0 || baseUri.getPort() > 65535 || baseUri.getRawUserInfo() != null
                || baseUri.getRawQuery() != null || baseUri.getRawFragment() != null
                || !Set.of("", "/").contains(baseUri.getRawPath()) || username == null || username.isBlank()
                || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Invalid local EMQX configuration");
        }
        this.api = baseUri.resolve("/api/v5/");
        this.username = username;
        this.password = password;
    }

    @Override
    public Result apply(Action action, String deviceId, char[] secret, String operationId, int expectedVersion, String traceId) {
        boolean issue = action == Action.REGISTER || action == Action.ROTATE;
        if (action == null || deviceId == null || !DEVICE_ID.matcher(deviceId).matches()
                || (issue ? secret == null || secret.length == 0 : secret != null)) {
            return Result.NOT_APPLIED;
        }
        boolean writing = false;
        try {
            var login = request(null, "POST", "login", Map.of("username", username, "password", password));
            String token = login.json(200).path("token").textValue();
            if (token == null || token.isBlank()) {
                return Result.NOT_APPLIED;
            }
            String user = USERS + "/" + deviceId;
            String rule = ACL + "/" + deviceId;
            String client = CLIENTS + deviceId;
            if (!issue) {
                writing = true;
                boolean removed = delete(token, user);
                removed &= delete(token, rule);
                removed &= disconnect(token, client);
                return removed && absent(token, user) && absent(token, rule) ? Result.SUCCESS : Result.UNKNOWN;
            }
            boolean rotate = action == Action.ROTATE;
            boolean replace = false;
            if (rotate) {
                Response existing = request(token, "GET", user, null);
                replace = !absent(existing, user);
                if (replace && !normalUser(existing.json(200), deviceId)) {
                    return Result.UNKNOWN;
                }
            } else if (!absent(token, rule)) {
                return Result.UNKNOWN;
            }
            writing = true;
            return issue(token, deviceId, secret, rotate, replace);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return writing ? Result.UNKNOWN : Result.NOT_APPLIED;
        } catch (IOException | RuntimeException failure) {
            return writing ? Result.UNKNOWN : Result.NOT_APPLIED;
        }
    }

    private Result issue(String token, String deviceId, char[] secret, boolean rotate, boolean replace)
            throws IOException, InterruptedException {
        String user = USERS + "/" + deviceId;
        String rule = ACL + "/" + deviceId;
        var account = replace
                ? request(token, "PUT", user, Map.of("password", secret, "is_superuser", false))
                : request(token, "POST", USERS, Map.of("user_id", deviceId, "password", secret, "is_superuser", false));
        if (!normalUser(account.json(replace ? 200 : 201), deviceId)) {
            return Result.UNKNOWN;
        }
        if (rotate && !disconnect(token, CLIENTS + deviceId)) {
            return Result.UNKNOWN;
        }
        var rules = permissions(deviceId);
        var assignment = Map.of("username", deviceId, "rules", rules);
        var written = rotate ? request(token, "PUT", rule, assignment)
                : request(token, "POST", ACL, List.of(assignment));
        if (written.status() != 204 || !normalUser(request(token, "GET", user, null).json(200), deviceId)) {
            return Result.UNKNOWN;
        }
        var readback = request(token, "GET", rule, null).json(200);
        return deviceId.equals(readback.path("username").textValue()) && matches(readback.path("rules"), rules)
                ? Result.SUCCESS : Result.UNKNOWN;
    }

    private static boolean normalUser(JsonNode user, String deviceId) {
        return deviceId.equals(user.path("user_id").textValue()) && user.path("is_superuser").isBoolean()
                && !user.path("is_superuser").booleanValue();
    }

    private static ArrayNode permissions(String deviceId) {
        String prefix = "robot/" + deviceId + "/";
        var rules = JSON.createArrayNode();
        for (String suffix : UPSTREAM) {
            rules.addObject().put("permission", "allow").put("action", "publish").put("topic", prefix + suffix);
        }
        rules.addObject().put("permission", "allow").put("action", "subscribe").put("topic", prefix + "command");
        return rules;
    }

    private static boolean matches(JsonNode actual, ArrayNode expected) {
        if (!actual.isArray() || actual.size() != expected.size()) {
            return false;
        }
        var remaining = new HashSet<JsonNode>();
        expected.forEach(remaining::add);
        for (var item : actual) {
            if (!(item instanceof ObjectNode entry)) {
                return false;
            }
            JsonNode qos = entry.remove("qos");
            JsonNode retain = entry.remove("retain");
            JsonNode topic = entry.path("topic");
            if (topic.isArray() && topic.size() == 1 && topic.get(0).isTextual()) {
                entry.set("topic", topic.get(0));
            }
            if ((qos != null && !qos.equals(JSON.createArrayNode().add(0).add(1).add(2)))
                    || (retain != null && !"all".equals(retain.textValue())) || !remaining.remove(entry)) {
                return false;
            }
        }
        return remaining.isEmpty();
    }

    private boolean disconnect(String token, String client) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        if (!delete(token, client)) {
            return false;
        }
        long delayMillis = 50;
        for (int attempt = 0; attempt < 20; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                return false;
            }
            Duration timeout = Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT.toNanos()));
            Response response = request(token, "GET", client, null, timeout);
            if (response.status() != 200) {
                return absent(response, client) && deadline - System.nanoTime() > 0;
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.MILLISECONDS.toNanos(delayMillis), deadline - System.nanoTime()));
            delayMillis = Math.min(500, delayMillis * 2);
        }
        return false;
    }

    private boolean delete(String token, String path) throws IOException, InterruptedException {
        var response = request(token, "DELETE", path, null);
        return response.status() == 204 || response.status() == 404;
    }

    private boolean absent(String token, String path) throws IOException, InterruptedException {
        return absent(request(token, "GET", path, null), path);
    }

    private static boolean absent(Response response, String path) throws IOException {
        if (response.status() == 200) {
            return false;
        }
        JsonNode error = response.json(404);
        String code = error.path("code").textValue();
        if (path.startsWith(CLIENTS)) {
            return "CLIENTID_NOT_FOUND".equals(code);
        }
        String reason = path.startsWith(USERS) ? "User not found" : "Not Found";
        if (!"NOT_FOUND".equals(code) || !reason.equals(error.path("message").textValue())) {
            throw new IOException("Unconfirmed EMQX resource status");
        }
        return true;
    }

    private Response request(String token, String method, String path, Object body) throws IOException, InterruptedException {
        return request(token, method, path, body, REQUEST_TIMEOUT);
    }

    private Response request(String token, String method, String path, Object body, Duration timeout)
            throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder(api.resolve(path)).timeout(timeout)
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        byte[] bytes = body == null ? new byte[0] : JSON.writeValueAsBytes(body);
        try {
            var request = builder.method(method, HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
            var pending = HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
            try {
                var response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
                return new Response(response.statusCode(), response.body());
            } catch (ExecutionException | TimeoutException failure) {
                throw new IOException("EMQX request failed");
            } finally {
                pending.cancel(true);
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private record Response(int status, byte[] body) {
        JsonNode json(int expected) throws IOException {
            if (status != expected) {
                throw new IOException("Unexpected EMQX response");
            }
            return JSON.readTree(body);
        }
    }
}
