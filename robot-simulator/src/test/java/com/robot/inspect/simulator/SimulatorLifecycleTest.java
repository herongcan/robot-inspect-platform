package com.robot.inspect.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SimulatorLifecycleTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BROKER = "ssl://localhost:8883";
    @TempDir Path directory;

    private Path secret(String name) throws IOException {
        Path file = Files.createFile(directory.resolve(name),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        return Files.writeString(file, UUID.randomUUID() + "\n");
    }

    private SimulatorConfig.Device device(String id, Path file) {
        return new SimulatorConfig.Device(id, HeartbeatProtocol.MQTT_VENDOR_A, file);
    }

    private SimulatorConfig config(String uri, Integer period, SimulatorConfig.Device... devices) {
        return new SimulatorConfig(uri, directory.resolve("ca.pem"), directory, period, List.of(devices));
    }

    @Test
    void rejectsDuplicateIdentityOrSharedCredentialBeforeConnecting() throws Exception {
        Path first = secret("one");
        Path second = secret("two");
        var robot = device("robot-1", first);
        assertEquals(10, config(BROKER, null, robot).heartbeatSeconds());
        assertEquals(2, config(BROKER, 2, robot, device("robot-2", second)).devices().size());
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1, robot, device("robot-1", second)));
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1, robot, device("robot-2", first)));
        Path alias = Files.createLink(directory.resolve("alias"), first);
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1, robot, device("robot-2", alias)));
    }

    @Test
    void rejectsUnsafeUrisTopicsAndIntervals() throws Exception {
        Path file = secret("device");
        var robot = device("robot", file);
        for (String uri : List.of("tcp://localhost:1883", "ssl://user@localhost:8883", BROKER + "?debug=1",
                BROKER + "/path", BROKER + "#x", "ssl://:8883", "ssl://localhost:0")) {
            assertThrows(IllegalArgumentException.class, () -> config(uri, 1, robot));
        }
        for (String id : List.of("", "../bad", "user/other", "+", "#", "a\nb")) {
            assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1, device(id, file)));
        }
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 0, robot));
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, -1, robot));
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1));
    }

    @Test
    void rejectsMissingReadableByOthersLinkedOrMalformedSecrets() throws Exception {
        Path file = secret("restricted");
        var robot = device("robot", file);
        assertArrayEquals(Files.readString(file).strip().toCharArray(), robot.readSecret());
        Path link = Files.createSymbolicLink(directory.resolve("link"), file);
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, 1, device("robot", link)));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(IllegalArgumentException.class, robot::readSecret);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        for (String invalid : List.of("", "  ", "line\nline", "a\0b")) {
            Files.writeString(file, invalid);
            assertThrows(IllegalArgumentException.class, () -> config(BROKER, null, robot));
        }
        Files.delete(file);
        assertThrows(IllegalArgumentException.class, () -> config(BROKER, null, robot));
    }

    @Test
    void jsonConfigRejectsUnknownProtocolsAndInlineSecretsWithoutEcho() throws Exception {
        Path file = secret("restricted");
        Path settings = directory.resolve("config.json");
        String json = JSON.writeValueAsString(config(BROKER, 3, device("robot", file)));
        Files.writeString(settings, json);
        assertEquals(3, SimulatorConfig.load(settings).heartbeatSeconds());
        String sensitive = UUID.randomUUID().toString();
        for (String invalid : List.of(json.replace("MQTT_VENDOR_A", sensitive), json.replace("\"MQTT_VENDOR_A\"", "0"),
                json.replace("\"deviceId\"", "\"password\":\"" + sensitive + "\",\"deviceId\""), json + " {}")) {
            Files.writeString(settings, invalid);
            var failure = assertThrows(IllegalArgumentException.class, () -> SimulatorConfig.load(settings));
            assertFalse(failure.toString().contains(sensitive));
            assertNull(failure.getCause());
        }
    }

    @Test
    void exactHeartbeatSchemasAndFreshIds() throws Exception {
        checkFrame(HeartbeatProtocol.MQTT_VENDOR_A, "messageId,deviceId,messageType,timestamp,sequence,traceId,schemaVersion,payload,protocolType");
        checkFrame(HeartbeatProtocol.MQTT_VENDOR_B, "mid,id,kind,ts,seq,trace,v,body,protocol");
    }

    private void checkFrame(HeartbeatProtocol protocol, String names) throws Exception {
        String[] keys = names.split(",");
        JsonNode frame = JSON.readTree(protocol.encode("robot-1", 42, 1700000000000L));
        JsonNode next = JSON.readTree(protocol.encode("robot-1", 43, 1700000000010L));
        assertEquals(9, frame.size());
        for (int key : new int[]{0, 5}) {
            assertTrue(frame.required(keys[key]).isTextual());
            assertFalse(frame.get(keys[key]).asText().isBlank());
            assertNotEquals(frame.get(keys[key]), next.get(keys[key]));
        }
        assertEquals("robot-1", frame.required(keys[1]).textValue());
        assertEquals("HEARTBEAT", frame.required(keys[2]).textValue());
        assertEquals(1700000000000L, frame.required(keys[3]).longValue());
        assertEquals(42, frame.required(keys[4]).longValue());
        assertEquals("1.0", frame.required(keys[6]).textValue());
        assertEquals(JSON.createObjectNode(), frame.required(keys[7]));
        assertEquals(protocol.name(), frame.required(keys[8]).textValue());
    }

    @Test
    void reservesBeforePublishAndRejectsSecondWriterOrCorruptWatermark() throws Exception {
        try (var first = SequenceStore.open(directory, "robot"); var other = SequenceStore.open(directory, "ROBOT")) {
            assertEquals(1, first.next());
            assertEquals(2, first.next());
            assertEquals(1, other.next());
            assertThrows(IOException.class, () -> SequenceStore.open(directory, "robot"));
        }
        try (var reopened = SequenceStore.open(directory, "robot")) {
            assertEquals(3, reopened.next());
        }
        try (var files = Files.list(directory)) {
            for (Path path : files.filter(path -> path.toString().endsWith(".seq")).toList()) {
                Files.writeString(path, "corrupt");
            }
        }
        assertThrows(IOException.class, () -> SequenceStore.open(directory, "robot"));
    }
}
