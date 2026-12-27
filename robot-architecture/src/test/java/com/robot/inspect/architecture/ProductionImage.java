package com.robot.inspect.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

record ProductionImage(JavaClasses classes, Map<String, String> moduleByClass,
                       Map<String, List<String>> sqlLiteralsByClass) {
    ProductionImage {
        moduleByClass = Map.copyOf(moduleByClass);
        sqlLiteralsByClass = Map.copyOf(sqlLiteralsByClass);
    }

    static ProductionImage load(ProjectLayout layout) throws IOException {
        return load(layout.productionClassDirectories());
    }

    static ProductionImage load(Map<String, Path> classDirectories) throws IOException {
        Map<String, String> owner = new TreeMap<>();
        Map<String, List<String>> sql = new TreeMap<>();
        List<Path> roots = new ArrayList<>();
        for (Map.Entry<String, Path> entry : new LinkedHashMap<>(classDirectories).entrySet()) {
            Path root = entry.getValue().toAbsolutePath().normalize();
            if (!Files.isDirectory(root)) {
                throw new IOException("Missing production class directory: " + root);
            }
            roots.add(root);
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith(".class")).sorted().toList()) {
                    String relative = root.relativize(file).toString().replace('\\', '/');
                    String className = relative.substring(0, relative.length() - ".class".length())
                            .replace('/', '.');
                    String previous = owner.putIfAbsent(className, entry.getKey());
                    if (previous != null) {
                        throw new IOException("Duplicate production class " + className + " in "
                                + previous + " and " + entry.getKey());
                    }
                    sql.put(className, SqlLiteralScanner.scan(Files.readAllBytes(file)));
                }
            }
        }
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPaths(roots);
        return new ProductionImage(classes, owner, sql);
    }
}
