package com.robot.inspect.simulator;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.attribute.PosixFilePermission.OWNER_READ;
import static java.nio.file.attribute.PosixFilePermission.OWNER_WRITE;

public record SimulatorConfig(String brokerUri, Path caFile, Path stateDirectory,
                              Integer heartbeatSeconds, List<Device> devices) {
    private static final int DEFAULT_HEARTBEAT_SECONDS = 10;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    public SimulatorConfig {
        URI endpoint = URI.create(brokerUri);
        if (!"ssl".equals(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getPort() < 1 || endpoint.getPort() > 65535 || endpoint.getUserInfo() != null
                || !endpoint.getPath().isEmpty() || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Expected ssl://host:port");
        }
        heartbeatSeconds = heartbeatSeconds == null ? DEFAULT_HEARTBEAT_SECONDS : heartbeatSeconds;
        if (heartbeatSeconds < 1 || caFile == null || stateDirectory == null || devices == null || devices.isEmpty()) {
            throw new IllegalArgumentException("Invalid simulator settings");
        }
        devices = List.copyOf(devices);
        var identities = new HashSet<String>();
        var credentials = new HashSet<Object>();
        for (Device device : devices) {
            if (!identities.add(device.deviceId()) || !credentials.add(device.fileKey())) {
                throw new IllegalArgumentException("Duplicate device or credential file");
            }
            Arrays.fill(device.readSecret(), '\0');
        }
    }

    public static SimulatorConfig load(Path settings) {
        try (var input = Files.newInputStream(settings)) {
            return JSON.readValue(input, SimulatorConfig.class);
        } catch (IOException | RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid simulator configuration or credentials");
        }
    }

    SSLSocketFactory socketFactory() throws GeneralSecurityException, IOException {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        try (var input = Files.newInputStream(caFile)) {
            var certificates = CertificateFactory.getInstance("X.509").generateCertificates(input);
            if (certificates.isEmpty()) {
                throw new GeneralSecurityException("Empty trust bundle");
            }
            for (var certificate : certificates) {
                trust.setCertificateEntry("ca-" + trust.size(), certificate);
            }
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        return tls.getSocketFactory();
    }

    public record Device(String deviceId, HeartbeatProtocol protocolType, Path secretFile, String failPointId,
                         boolean suppressFirstAck, int firstAckDelayMillis) {
        private static final Set<PosixFilePermission> OWNER_ONLY = Set.of(OWNER_READ, OWNER_WRITE);
        private static final int MAX_SECRET_BYTES = 65535;

        public Device(String deviceId, HeartbeatProtocol protocolType, Path secretFile) {
            this(deviceId, protocolType, secretFile, null, false, 0);
        }

        public Device {
            if (deviceId == null || deviceId.isBlank() || deviceId.matches("(?s).*[+#/\\p{Cntrl}].*")
                    || protocolType == null || secretFile == null || (failPointId != null && failPointId.isBlank())) {
                throw new IllegalArgumentException("Invalid device settings");
            }
            if (firstAckDelayMillis < 0 || firstAckDelayMillis > 10_000
                    || (suppressFirstAck && firstAckDelayMillis > 0)) {
                throw new IllegalArgumentException("Invalid first command ACK fault");
            }
        }

        private Object fileKey() {
            try {
                var attributes = Files.readAttributes(secretFile, PosixFileAttributes.class, NOFOLLOW_LINKS);
                var owner = secretFile.getFileSystem().getUserPrincipalLookupService()
                        .lookupPrincipalByName(System.getProperty("user.name"));
                if (!attributes.isRegularFile() || !attributes.owner().equals(owner)
                        || !attributes.permissions().contains(OWNER_READ) || !OWNER_ONLY.containsAll(attributes.permissions())
                        || !Integer.valueOf(1).equals(Files.getAttribute(secretFile, "unix:nlink", NOFOLLOW_LINKS))
                        || attributes.fileKey() == null) {
                    throw new IllegalArgumentException("Expected a private regular credential file");
                }
                return attributes.fileKey();
            } catch (IOException | UnsupportedOperationException failure) {
                throw new IllegalArgumentException("Cannot verify credential file");
            }
        }

        char[] readSecret() {
            Object identity = fileKey();
            try (var input = Files.newInputStream(secretFile, NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(MAX_SECRET_BYTES + 3);
                try {
                    int length = bytes.length;
                    if (length > 0 && bytes[length - 1] == '\n') {
                        length--;
                        if (length > 0 && bytes[length - 1] == '\r') {
                            length--;
                        }
                    }
                    if (length == 0 || length > MAX_SECRET_BYTES || !identity.equals(fileKey())) {
                        throw new IllegalArgumentException("Invalid credential file");
                    }
                    var chars = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length));
                    try {
                        if (chars.chars().allMatch(Character::isWhitespace) || chars.chars().anyMatch(Character::isISOControl)) {
                            throw new IllegalArgumentException("Expected a single nonblank credential");
                        }
                        return Arrays.copyOf(chars.array(), chars.remaining());
                    } finally {
                        Arrays.fill(chars.array(), '\0');
                    }
                } finally {
                    Arrays.fill(bytes, (byte) 0);
                }
            } catch (IOException failure) {
                throw new IllegalArgumentException("Cannot read credential file");
            }
        }
    }
}
