package com.robot.inspect.architecture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

final class HistoricalRatchet {
    record Change(String kind, ArchitectureFinding finding, int allowed, int actual) {
        String describe() {
            return kind + " " + finding.key() + " (baseline=" + allowed + ", actual=" + actual + ")";
        }
    }

    private HistoricalRatchet() {}

    static Map<ArchitectureFinding, Integer> read(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw new IOException("Missing architecture ratchet: " + path);
        }
        Map<ArchitectureFinding, Integer> result = new TreeMap<>();
        for (String rawLine : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] countAndKey = line.split("\\t", 2);
            if (countAndKey.length != 2) {
                throw new IOException("Malformed ratchet line in " + path + ": " + rawLine);
            }
            int count;
            try {
                count = Integer.parseInt(countAndKey[0]);
            } catch (NumberFormatException failure) {
                throw new IOException("Malformed ratchet count in " + path + ": " + rawLine, failure);
            }
            String[] parts = countAndKey[1].split("\\|", 5);
            if (parts.length != 5 || count < 1) {
                throw new IOException("Malformed ratchet entry in " + path + ": " + rawLine);
            }
            ArchitectureFinding finding = ArchitectureFinding.of(parts[0], parts[1], parts[2], parts[3], parts[4]);
            Integer previous = result.put(finding, count);
            if (previous != null) {
                throw new IOException("Duplicate ratchet entry in " + path + ": " + finding.key());
            }
        }
        return result;
    }

    static void write(Path path, Map<ArchitectureFinding, Integer> findings, String header) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String headerLine : header.split("\\R")) {
            lines.add("# " + headerLine);
        }
        for (Map.Entry<ArchitectureFinding, Integer> entry : new TreeMap<>(findings).entrySet()) {
            if (entry.getValue() < 1) {
                throw new IllegalArgumentException("Zero count finding: " + entry.getKey().key());
            }
            lines.add(entry.getValue() + "\t" + entry.getKey().key());
        }
        Files.createDirectories(path.toAbsolutePath().getParent());
        Files.write(path, lines, StandardCharsets.UTF_8);
    }

    static List<Change> compare(Map<ArchitectureFinding, Integer> baseline,
                                Map<ArchitectureFinding, Integer> actual) {
        TreeSet<ArchitectureFinding> keys = new TreeSet<>();
        keys.addAll(baseline.keySet());
        keys.addAll(actual.keySet());
        List<Change> changes = new ArrayList<>();
        for (ArchitectureFinding key : keys) {
            int allowed = baseline.getOrDefault(key, 0);
            int current = actual.getOrDefault(key, 0);
            if (current == allowed) {
                continue;
            }
            String kind;
            if (allowed == 0) {
                kind = "ADDED";
            } else if (current == 0) {
                kind = "STALE";
            } else if (current > allowed) {
                kind = "EXPANDED";
            } else {
                kind = "SHRUNK";
            }
            changes.add(new Change(kind, key, allowed, current));
        }
        return List.copyOf(changes);
    }

    static void assertExact(String label, Map<ArchitectureFinding, Integer> baseline,
                            Map<ArchitectureFinding, Integer> actual) {
        List<Change> changes = compare(baseline, actual);
        if (changes.isEmpty()) {
            return;
        }
        StringBuilder message = new StringBuilder(label)
                .append(" mismatch: ").append(changes.size()).append(" ratchet difference(s)");
        for (Change change : changes) {
            message.append(System.lineSeparator()).append("  ").append(change.describe());
        }
        throw new AssertionError(message.toString());
    }
}
