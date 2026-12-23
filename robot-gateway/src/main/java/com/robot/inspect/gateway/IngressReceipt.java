package com.robot.inspect.gateway;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

final class IngressReceipt {
    private final Path path;

    IngressReceipt(Path directory, int packetId) {
        path = directory.resolve(packetId + ".receipt");
    }

    long receive(String topic, byte[] body, long now) throws IOException, NoSuchAlgorithmException {
        var digest = MessageDigest.getInstance("SHA-256");
        digest.update(topic.getBytes(UTF_8));
        digest.update((byte) 0);
        byte[] hash = digest.digest(body);
        if (!Files.notExists(path)) {
            var saved = ByteBuffer.wrap(Files.readAllBytes(path));
            if (saved.remaining() != hash.length + Long.BYTES) {
                throw new IOException("Invalid ingress receipt");
            }
            long received = saved.getLong();
            if (Arrays.equals(saved.array(), Long.BYTES, saved.limit(), hash, 0, hash.length)) {
                return received;
            }
        }
        Path pending = path.resolveSibling(path.getFileName() + ".tmp");
        Files.write(pending, ByteBuffer.allocate(Long.BYTES + hash.length).putLong(now).put(hash).array());
        try (var channel = FileChannel.open(pending, WRITE)) {
            channel.force(true);
        }
        Files.move(pending, path, ATOMIC_MOVE, REPLACE_EXISTING);
        return now;
    }

    void complete() throws IOException {
        Files.deleteIfExists(path);
    }
}
