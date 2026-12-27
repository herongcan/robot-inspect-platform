package com.robot.inspect.architecture;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class SqlLiteralScanner {
    private static final Pattern SQL = Pattern.compile(
            "(?is)^(?:"
                    + "SELECT\\s+.+\\s+FROM\\s+.*"
                    + "|INSERT\\s+INTO\\s+\\S+.*"
                    + "|UPDATE\\s+[A-Za-z0-9_.\"`]+\\s+SET\\s+.*"
                    + "|DELETE\\s+FROM\\s+\\S+.*"
                    + "|CREATE\\s+(?:UNIQUE\\s+)?(?:TABLE|INDEX)\\s+\\S+.*"
                    + "|ALTER\\s+TABLE\\s+\\S+.*"
                    + "|DROP\\s+TABLE\\s+\\S+.*"
                    + ")$");

    private SqlLiteralScanner() {}

    static List<String> scan(byte[] classBytes) {
        Set<String> unique = new LinkedHashSet<>();
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(classBytes))) {
            if (input.readInt() != 0xCAFEBABE) {
                return List.of();
            }
            input.readUnsignedShort();
            input.readUnsignedShort();
            int constantPoolCount = input.readUnsignedShort();
            for (int index = 1; index < constantPoolCount; index++) {
                int tag = input.readUnsignedByte();
                switch (tag) {
                    case 1 -> {
                        String value = normalizeSql(input.readUTF());
                        if (SQL.matcher(value).matches()) {
                            unique.add(value);
                        }
                    }
                    case 3, 4 -> input.skipBytes(4);
                    case 5, 6 -> {
                        input.skipBytes(8);
                        index++;
                    }
                    case 7, 8, 16, 19, 20 -> input.skipBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> input.skipBytes(4);
                    case 15 -> input.skipBytes(3);
                    default -> throw new IOException("Unsupported constant pool tag " + tag);
                }
            }
            return new ArrayList<>(unique);
        } catch (IOException invalidClass) {
            throw new IllegalArgumentException("Invalid production class file", invalidClass);
        }
    }

    private static String normalizeSql(String value) {
        return value.trim().replaceAll("\\s+", " ");
    }
}
