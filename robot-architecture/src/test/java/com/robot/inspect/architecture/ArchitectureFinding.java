package com.robot.inspect.architecture;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

record ArchitectureFinding(String rule, String module, String subject, String member, String target)
        implements Comparable<ArchitectureFinding> {
    ArchitectureFinding {
        requireToken(rule, "rule");
        requireToken(module, "module");
        requireToken(subject, "subject");
        requireToken(member, "member");
        Objects.requireNonNull(target, "target");
        if (target.contains("\t") || target.contains("\n") || target.contains("\r")) {
            throw new IllegalArgumentException("Target must be single-line: " + target);
        }
    }

    static ArchitectureFinding of(String rule, String module, String subject, String member, String target) {
        return new ArchitectureFinding(rule, module, subject, member, target);
    }

    static String encodeSqlLiteral(String normalizedSql) {
        return "sql:" + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(normalizedSql.getBytes(StandardCharsets.UTF_8));
    }

    String displayTarget() {
        if (!target.startsWith("sql:")) {
            return target;
        }
        byte[] bytes = Base64.getUrlDecoder().decode(target.substring(4));
        return "sql:" + new String(bytes, StandardCharsets.UTF_8);
    }

    String key() {
        return rule + "|" + module + "|" + subject + "|" + member + "|" + target;
    }

    @Override
    public int compareTo(ArchitectureFinding other) {
        return key().compareTo(other.key());
    }

    private static void requireToken(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.contains("|") || value.contains("\t")
                || value.contains("\n") || value.contains("\r")) {
            throw new IllegalArgumentException("Invalid " + name + ": " + value);
        }
    }
}
