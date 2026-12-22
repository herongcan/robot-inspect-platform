package com.robot.inspect.simulator;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HexFormat;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

final class SequenceStore implements AutoCloseable {
    private final FileChannel lockChannel;
    private final Path watermark;
    private long current;

    private SequenceStore(FileChannel lockChannel, Path watermark, long current) {
        this.lockChannel = lockChannel;
        this.watermark = watermark;
        this.current = current;
    }

    static SequenceStore open(Path directory, String deviceId) throws IOException {
        Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        String key = HexFormat.of().formatHex(deviceId.getBytes(UTF_8));
        Path watermark = directory.resolve(key + ".seq");
        FileChannel channel = FileChannel.open(directory.resolve(key + ".lock"), CREATE, WRITE, NOFOLLOW_LINKS);
        try {
            if (channel.tryLock() == null) {
                throw new IOException("Device sequence already in use");
            }
            long current = 0;
            if (!Files.notExists(watermark, NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(watermark, NOFOLLOW_LINKS) || Files.size(watermark) > 19) {
                    throw new IOException("Invalid sequence file");
                }
                current = Long.parseLong(Files.readString(watermark));
                if (current < 1) {
                    throw new IOException("Invalid sequence value");
                }
            }
            return new SequenceStore(channel, watermark, current);
        } catch (OverlappingFileLockException | NumberFormatException failure) {
            channel.close();
            throw new IOException("Unavailable or corrupt sequence");
        } catch (IOException | RuntimeException failure) {
            channel.close();
            throw failure;
        }
    }

    synchronized long next() throws IOException {
        if (!lockChannel.isOpen() || current == Long.MAX_VALUE) {
            throw new IOException("Sequence unavailable");
        }
        long reserved = current + 1;
        Path pending = Files.createTempFile(watermark.getParent(), "sequence-", ".tmp");
        try {
            try (var output = FileChannel.open(pending, WRITE)) {
                ByteBuffer bytes = UTF_8.encode(Long.toString(reserved));
                while (bytes.hasRemaining()) {
                    output.write(bytes);
                }
                output.force(true);
            }
            Files.move(pending, watermark, ATOMIC_MOVE, REPLACE_EXISTING);
            current = reserved;
            return reserved;
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        lockChannel.close();
    }
}
