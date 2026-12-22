package com.robot.inspect.mqtt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.robot.inspect.common.device.DeviceBroker.Action;
import com.robot.inspect.common.device.DeviceBroker.Result;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class EmqxDeviceBrokerTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ID = "rb-0123456789abcdef0123456789abcdef";
    private static final String USERS = "/authentication/password_based:built_in_database/users";
    private static final String ACL = "/authorization/sources/built_in_database/rules/users";
    private static final String USER = USERS + "/" + ID;
    private static final String RULE = ACL + "/" + ID;
    private static final String CLIENT = "/clients/" + ID;
    private final String password = UUID.randomUUID().toString();
    private final String token = UUID.randomUUID().toString();
    private final char[] secret = UUID.randomUUID().toString().toCharArray();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private EmqxDeviceBroker broker;
    private volatile boolean user;
    private volatile boolean live;
    private long disconnectAt;
    private volatile JsonNode acl;
    private volatile String fault = "";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v5/", this::serve);
        server.start();
        broker = new EmqxDeviceBroker(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "admin", password);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private Result apply(Action action) {
        return broker.apply(action, ID, action == Action.REGISTER || action == Action.ROTATE ? secret : null,
                UUID.randomUUID().toString(), 1, "trace");
    }

    @Test
    void createsNormalUserBeforeExactAclAndReadsBothBack() {
        char[] before = secret.clone();
        assertEquals(Result.SUCCESS, apply(Action.REGISTER));
        assertArrayEquals(before, secret);
        assertTrue(calls.indexOf("POST " + USERS) >= 0);
        assertTrue(calls.indexOf("POST " + USERS) < calls.indexOf("POST " + ACL));
        assertTrue(calls.lastIndexOf("GET " + USER) > calls.indexOf("POST " + USERS));
        assertTrue(calls.lastIndexOf("GET " + RULE) > calls.indexOf("POST " + ACL));
        var expected = new ArrayList<JsonNode>();
        for (var suffix : List.of("heartbeat", "telemetry", "status", "event", "command/ack", "command/result", "command")) {
            expected.add(JSON.valueToTree(Map.of("permission", "allow", "action", suffix.equals("command") ? "subscribe" : "publish",
                    "topic", "robot/" + ID + "/" + suffix)));
        }
        assertEquals(ID, acl.path("username").textValue());
        for (JsonNode rule : acl.path("rules")) {
            assertTrue(expected.remove(rule));
        }
        assertTrue(expected.isEmpty());
    }

    @Test
    void acceptsSingleTopicArraysAndDefaultRuleOptionsOnly() {
        fault = "singleTopic";
        assertEquals(Result.SUCCESS, apply(Action.REGISTER));
        fault = "multipleTopics";
        assertEquals(Result.UNKNOWN, apply(Action.ROTATE));
    }

    @Test
    void rotateNeverOverwritesConflictingAccount() {
        user = true;
        fault = "wrongUser";
        assertEquals(Result.UNKNOWN, apply(Action.ROTATE));
        assertFalse(calls.contains("PUT " + USER));
    }

    @Test
    void noReplayOfUnconfirmedIssueAndRecoveryRemovesResidue() {
        fault = "aclFailure";
        assertEquals(Result.UNKNOWN, apply(Action.REGISTER));
        assertTrue(user);
        assertEquals(1, calls.stream().filter(call -> call.equals("POST " + USERS)).count());
        fault = "";
        live = true;
        assertEquals(Result.SUCCESS, apply(Action.BLOCK));
        assertFalse(user || live || acl != null);
    }

    @Test
    void rotatesKicksAndCanReissueAfterRevocation() {
        assertEquals(Result.SUCCESS, apply(Action.REGISTER));
        live = true;
        calls.clear();
        assertEquals(Result.SUCCESS, apply(Action.ROTATE));
        assertTrue(calls.contains("PUT " + USER));
        assertTrue(calls.indexOf("DELETE " + CLIENT) > calls.indexOf("PUT " + USER));
        assertTrue(calls.lastIndexOf("GET " + CLIENT) > calls.indexOf("DELETE " + CLIENT));
        assertFalse(live);
        assertEquals(Result.SUCCESS, apply(Action.REVOKE));
        assertEquals(Result.SUCCESS, apply(Action.ROTATE));
        assertTrue(user);
        assertNotNull(acl);
    }

    @ParameterizedTest
    @EnumSource(value = Action.class, names = {"REVOKE", "DISABLE", "BLOCK"})
    void blocksRepeatedlyAndVerifiesAllResources(Action action) {
        assertEquals(Result.SUCCESS, apply(Action.REGISTER));
        live = true;
        calls.clear();
        assertEquals(Result.SUCCESS, apply(action));
        for (String resource : List.of(USER, RULE, CLIENT)) {
            assertTrue(calls.contains("DELETE " + resource));
            assertTrue(calls.lastIndexOf("GET " + resource) > calls.indexOf("DELETE " + resource));
        }
        assertFalse(live || user || acl != null);
        assertEquals(Result.SUCCESS, apply(action));
    }

    @ParameterizedTest
    @ValueSource(strings = {"readSuperuser", "wrongUser", "duplicateRule", "wildcard", "wrongOwner", "deleteAclFailure", "stillConnected", "bad404", "lostWrite", "aclFailure"})
    void neverConfirmsAmbiguousMutation(String failure) {
        boolean blocking = List.of("deleteAclFailure", "stillConnected", "bad404").contains(failure);
        if (blocking) {
            assertEquals(Result.SUCCESS, apply(Action.REGISTER));
            live = true;
        }
        fault = failure;
        assertEquals(Result.UNKNOWN, apply(blocking ? Action.BLOCK : Action.REGISTER));
    }

    @Test
    void waitsForExplicitAbsenceAfterDelayedDisconnect() {
        live = true;
        fault = "delayedDisconnect";
        assertEquals(Result.SUCCESS, apply(Action.BLOCK));
        assertFalse(live);
        assertEquals(1, calls.stream().filter(("DELETE " + CLIENT)::equals).count());
        long polls = calls.stream().filter(("GET " + CLIENT)::equals).count();
        assertTrue(polls > 3 && polls <= 20);
    }

    @Test
    void refusesUnsafeOriginsAndInvalidInputsWithoutDeviceWrites() {
        for (String origin : List.of("http://example.com", "http://127.0.0.1.example.com", "ftp://localhost", "http://user@localhost",
                "http://localhost/api", "https://localhost?x=1", "http://localhost#x")) {
            assertThrows(IllegalArgumentException.class, () -> new EmqxDeviceBroker(URI.create(origin), "admin", password));
        }
        for (String id : List.of("__rejected_identity__", "rb-123", ID + "/", ID.toUpperCase(), "platform")) {
            assertEquals(Result.NOT_APPLIED, broker.apply(Action.REGISTER, id, secret, "op", 0, "trace"));
        }
        assertEquals(Result.NOT_APPLIED, broker.apply(Action.REGISTER, ID, null, "op", 0, "trace"));
        assertEquals(Result.NOT_APPLIED, broker.apply(Action.BLOCK, ID, secret, "op", 1, "trace"));
        assertTrue(calls.isEmpty());
        fault = "login";
        assertEquals(Result.NOT_APPLIED, apply(Action.REGISTER));
        assertEquals(List.of("POST /login"), calls);
    }

    private void serve(HttpExchange request) throws IOException {
        try (request) {
            String path = request.getRequestURI().getPath().substring("/api/v5".length());
            String method = request.getRequestMethod();
            calls.add(method + " " + path);
            JsonNode body = JSON.readTree(request.getRequestBody());
            if (path.equals("/login")) {
                boolean valid = password.equals(body.path("password").textValue()) && "admin".equals(body.path("username").textValue());
                reply(request, valid && !fault.equals("login") ? 200 : 401, Map.of("token", token));
            } else if (!("Bearer " + token).equals(request.getRequestHeaders().getFirst("Authorization"))) {
                reply(request, 403, Map.of());
            } else if (method.equals("GET")) {
                read(request, path);
            } else if (method.equals("DELETE")) {
                remove(request, path);
            } else if (path.equals(USERS) || path.equals(USER)) {
                boolean create = path.equals(USERS);
                if (!(create ? method.equals("POST") && ID.equals(body.path("user_id").textValue()) && !user : method.equals("PUT") && user)
                        || body.path("is_superuser").asBoolean(true) || !String.valueOf(secret).equals(body.path("password").textValue())) {
                    reply(request, 400, Map.of());
                    return;
                }
                user = true;
                reply(request, fault.equals("lostWrite") ? 503 : create ? 201 : 200, Map.of("user_id", ID, "is_superuser", false));
            } else if (path.equals(ACL) || path.equals(RULE)) {
                acl = path.equals(ACL) ? body.get(0) : body;
                reply(request, fault.equals("aclFailure") ? 500 : 204, null);
            } else {
                reply(request, 400, Map.of());
            }
        }
    }

    private void read(HttpExchange request, String path) throws IOException {
        if (path.equals(USER) && user) {
            reply(request, 200, Map.of("user_id", fault.equals("wrongUser") ? "other" : ID, "is_superuser", fault.equals("readSuperuser")));
        } else if (path.equals(RULE) && acl != null) {
            var copy = (ObjectNode) acl.deepCopy();
            var rules = (ArrayNode) copy.get("rules");
            var first = (ObjectNode) rules.get(0);
            switch (fault) {
                case "duplicateRule" -> rules.set(1, first);
                case "wildcard" -> first.put("topic", "robot/#");
                case "wrongOwner" -> copy.put("username", "other");
                case "singleTopic", "multipleTopics" -> {
                    var topic = first.remove("topic");
                    var topics = first.putArray("topic").add(topic);
                    if (fault.equals("multipleTopics")) {
                        topics.add("robot/#");
                    }
                    first.putArray("qos").add(0).add(1).add(2);
                    first.put("retain", "all");
                }
            }
            reply(request, 200, copy);
        } else if (path.equals(CLIENT) && live) {
            if (fault.equals("delayedDisconnect") && System.nanoTime() - disconnectAt >= 0) {
                live = false;
                missing(request, path);
                return;
            }
            reply(request, 200, Map.of("clientid", ID, "connected", true));
        } else if (fault.equals("bad404")) {
            reply(request, 404, Map.of("code", "NOT_FOUND", "message", "No route"));
        } else {
            missing(request, path);
        }
    }

    private void remove(HttpExchange request, String path) throws IOException {
        if (path.equals(USER) && user) {
            user = false;
        } else if (path.equals(RULE) && acl != null) {
            if (fault.equals("deleteAclFailure")) {
                reply(request, 500, Map.of());
                return;
            }
            acl = null;
        } else if (path.equals(CLIENT) && live) {
            live = fault.equals("stillConnected") || fault.equals("delayedDisconnect");
            disconnectAt = System.nanoTime() + 5_100_000_000L;
        } else {
            missing(request, path);
            return;
        }
        reply(request, 204, null);
    }

    private void missing(HttpExchange request, String path) throws IOException {
        String message = path.equals(USER) ? "User not found" : path.equals(CLIENT) ? "Client ID not found" : "Not Found";
        reply(request, 404, Map.of("code", path.equals(CLIENT) ? "CLIENTID_NOT_FOUND" : "NOT_FOUND", "message", message));
    }

    private void reply(HttpExchange request, int status, Object body) throws IOException {
        byte[] bytes = body == null ? new byte[0] : JSON.writeValueAsBytes(body);
        request.getResponseHeaders().set("Content-Type", "application/json");
        request.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        request.getResponseBody().write(bytes);
    }
}
