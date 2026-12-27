package com.robot.inspect.architecture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArchitectureFixtureGateTest {
    @TempDir
    Path temp;

    @Test
    void rejectsNewProductionRestControllerInPlatform() throws Exception {
        ProductionImage image = compileFixture(Map.of(
                "robot-platform", Map.of(
                        "NewController.java", """
                                package fixture.platform;
                                import org.springframework.web.bind.annotation.RestController;
                                @RestController
                                public class NewController {}
                                """)));
        Map<ArchitectureFinding, Integer> findings = ArchitectureRuleSet.analyze(image);

        assertThat(findings.keySet()).anySatisfy(finding -> {
            assertThat(finding.rule()).isEqualTo(ArchitectureRuleSet.REST_CONTROLLER_PLACEMENT);
            assertThat(finding.subject()).isEqualTo("fixture.platform.NewController");
        });
        assertGateIsRed(findings);
    }

    @Test
    void rejectsNewJdbcFieldCallAndSqlLiteralInPlatform() throws Exception {
        ProductionImage image = compileFixture(Map.of(
                "robot-platform", Map.of(
                        "NewJdbcGateway.java", """
                                package fixture.platform;
                                import org.springframework.jdbc.core.JdbcTemplate;
                                public class NewJdbcGateway {
                                    private final JdbcTemplate jdbc;
                                    public NewJdbcGateway(JdbcTemplate jdbc) { this.jdbc = jdbc; }
                                    public void load() { jdbc.queryForList("SELECT id FROM sample_table"); }
                                }
                                """)));
        Map<ArchitectureFinding, Integer> findings = ArchitectureRuleSet.analyze(image);

        ArchitectureFinding member = ArchitectureFinding.of(
                ArchitectureRuleSet.DIRECT_PERSISTENCE, "robot-platform", "fixture.platform.NewJdbcGateway",
                "method:load()",
                "org.springframework.jdbc.core.JdbcTemplate#queryForList(java.lang.String)");
        ArchitectureFinding sql = ArchitectureFinding.of(
                ArchitectureRuleSet.SQL_LITERAL, "robot-platform", "fixture.platform.NewJdbcGateway",
                "literal", ArchitectureFinding.encodeSqlLiteral("SELECT id FROM sample_table"));
        assertThat(findings).containsKey(member);
        assertThat(findings).containsKey(sql);
        assertGateIsRed(findings);
    }

    @Test
    void normalizesCompilerGeneratedLambdaNamesToStableMemberIdentity() throws Exception {
        ProductionImage image = compileFixture(Map.of(
                "robot-platform", Map.of(
                        "LambdaJdbcGateway.java", """
                                package fixture.platform;
                                import org.springframework.jdbc.core.JdbcTemplate;
                                public class LambdaJdbcGateway {
                                    private final JdbcTemplate jdbc;
                                    public LambdaJdbcGateway(JdbcTemplate jdbc) { this.jdbc = jdbc; }
                                    public void load() {
                                        java.util.function.Consumer<String> task =
                                                ignored -> jdbc.queryForList("SELECT id FROM sample_table");
                                        task.accept("load");
                                    }
                                }
                                """)));
        Map<ArchitectureFinding, Integer> findings = ArchitectureRuleSet.analyze(image);

        assertThat(findings.keySet()).anySatisfy(finding -> {
            assertThat(finding.rule()).isEqualTo(ArchitectureRuleSet.DIRECT_PERSISTENCE);
            assertThat(finding.subject()).isEqualTo("fixture.platform.LambdaJdbcGateway");
            assertThat(finding.member()).isEqualTo("method:load()");
            assertThat(finding.target())
                    .isEqualTo("org.springframework.jdbc.core.JdbcTemplate#queryForList(java.lang.String)");
        });
        assertThat(findings.keySet())
                .filteredOn(finding -> finding.subject().equals("fixture.platform.LambdaJdbcGateway"))
                .noneMatch(finding -> finding.member().contains("lambda$"));
        assertGateIsRed(findings);
    }

    @Test
    void rejectsMapperAndSqlOwnershipInApplicationBytecode() throws Exception {
        ProductionImage image = compileFixture(Map.of(
                "robot-application/device-application", Map.of(
                        "LeakyMapper.java", """
                                package fixture.device;
                                import org.apache.ibatis.annotations.Mapper;
                                @Mapper
                                public interface LeakyMapper {}
                                """)));
        Map<ArchitectureFinding, Integer> findings = ArchitectureRuleSet.analyze(image);

        assertThat(findings.keySet()).anySatisfy(finding -> {
            assertThat(finding.rule()).isEqualTo(ArchitectureRuleSet.DIRECT_PERSISTENCE);
            assertThat(finding.subject()).isEqualTo("fixture.device.LeakyMapper");
            assertThat(finding.target()).isEqualTo("@org.apache.ibatis.annotations.Mapper");
        });
        assertGateIsRed(findings);
    }

    @Test
    void rejectsWebSocketProtocolTypesInPlatform() throws Exception {
        ProductionImage image = compileFixture(Map.of(
                "robot-platform", Map.of(
                        "NewSocketEndpoint.java", """
                                package fixture.platform;
                                import org.springframework.web.socket.TextMessage;
                                import org.springframework.web.socket.WebSocketSession;
                                import org.springframework.web.socket.handler.TextWebSocketHandler;
                                public class NewSocketEndpoint extends TextWebSocketHandler {
                                    @Override
                                    protected void handleTextMessage(WebSocketSession session, TextMessage message) {}
                                }
                                """)));
        Map<ArchitectureFinding, Integer> findings = ArchitectureRuleSet.analyze(image);

        assertThat(findings.keySet()).anySatisfy(finding -> {
            assertThat(finding.rule()).isEqualTo(ArchitectureRuleSet.WEBSOCKET_OWNERSHIP);
            assertThat(finding.subject()).isEqualTo("fixture.platform.NewSocketEndpoint");
            assertThat(finding.target())
                    .isEqualTo("extends:org.springframework.web.socket.handler.TextWebSocketHandler");
        });
        assertGateIsRed(findings);
    }

    @Test
    void rejectsOneAddedJdbcCallInAnAlreadyLegacyMethod() {
        ArchitectureFinding call = ArchitectureFinding.of(
                ArchitectureRuleSet.DIRECT_PERSISTENCE, "robot-platform", "fixture.Legacy",
                "method:save()", "org.springframework.jdbc.core.JdbcTemplate#update(java.lang.String)");
        assertThatThrownBy(() -> HistoricalRatchet.assertExact(
                "fixture red gate", Map.of(call, 1), Map.of(call, 2)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("EXPANDED")
                .hasMessageContaining(call.key());
    }

    @Test
    void expandsRatchetForOneAddedJdbcCallInCompiledLegacyBytecode() throws Exception {
        String source = """
                package fixture.platform;
                import org.springframework.jdbc.core.JdbcTemplate;
                public class LegacyJdbcGateway {
                    private final JdbcTemplate jdbc;
                    public LegacyJdbcGateway(JdbcTemplate jdbc) { this.jdbc = jdbc; }
                    public void save() {
                        %s
                    }
                }
                """;
        Path legacyClasses = compileModule(temp.resolve("legacy"), "robot-platform", Map.of(
                "LegacyJdbcGateway.java", source.formatted(
                        "jdbc.update(\"UPDATE sample_table SET value = ?\", 1);")), List.of());
        Path expandedClasses = compileModule(temp.resolve("expanded"), "robot-platform", Map.of(
                "LegacyJdbcGateway.java", source.formatted("""
                        jdbc.update("UPDATE sample_table SET value = ?", 1);
                        jdbc.update("UPDATE sample_table SET value = ?", 2);
                        """)), List.of());

        Map<ArchitectureFinding, Integer> baseline = ArchitectureRuleSet.analyze(
                ProductionImage.load(Map.of("robot-platform", legacyClasses)));
        Map<ArchitectureFinding, Integer> actual = ArchitectureRuleSet.analyze(
                ProductionImage.load(Map.of("robot-platform", expandedClasses)));
        ArchitectureFinding expanded = ArchitectureFinding.of(
                ArchitectureRuleSet.DIRECT_PERSISTENCE, "robot-platform",
                "fixture.platform.LegacyJdbcGateway", "method:save()",
                "org.springframework.jdbc.core.JdbcTemplate#update(java.lang.String,[Ljava.lang.Object;)");

        assertThat(baseline).containsEntry(expanded, 1);
        assertThat(actual).containsEntry(expanded, 2);
        assertThatThrownBy(() -> HistoricalRatchet.assertExact("compiled fixture", baseline, actual))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("EXPANDED")
                .hasMessageContaining(expanded.key())
                .hasMessageContaining("baseline=1, actual=2");
    }

    @Test
    void mavenGateRejectsNewPersistenceWebSocketDependencyAndCycle() throws Exception {
        writePom(temp.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId><artifactId>fixture-root</artifactId><version>1</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>robot-application/demo-application</module>
                    <module>robot-infrastructure/demo-infrastructure</module>
                    <module>robot-platform</module>
                  </modules>
                </project>
                """);
        writePom(temp.resolve("robot-application/demo-application/pom.xml"), modulePom(
                "demo-application", """
                        <dependency><groupId>com.robot.inspect</groupId><artifactId>demo-infrastructure</artifactId></dependency>
                        <dependency><groupId>org.springframework</groupId><artifactId>spring-jdbc</artifactId></dependency>
                        """));
        writePom(temp.resolve("robot-infrastructure/demo-infrastructure/pom.xml"), modulePom(
                "demo-infrastructure", """
                        <dependency><groupId>com.robot.inspect</groupId><artifactId>demo-application</artifactId></dependency>
                        """));
        writePom(temp.resolve("robot-platform/pom.xml"), modulePom(
                "robot-platform", """
                        <dependency><groupId>org.springframework.boot</groupId><artifactId>spring-boot-starter-websocket</artifactId></dependency>
                        """));

        Map<ArchitectureFinding, Integer> findings = MavenDependencyRules.analyze(ProjectLayout.at(temp));

        assertThat(findings.keySet()).anyMatch(f -> f.rule().equals(MavenDependencyRules.PERSISTENCE_DEPENDENCY));
        assertThat(findings.keySet()).anyMatch(f -> f.rule().equals(MavenDependencyRules.WEBSOCKET_DEPENDENCY));
        assertThat(findings.keySet()).anyMatch(f -> f.rule().equals(MavenDependencyRules.MODULE_DIRECTION));
        assertThat(findings.keySet()).anyMatch(f -> f.rule().equals(MavenDependencyRules.MODULE_CYCLE));
        assertGateIsRed(findings);
    }

    @Test
    void allowsInfrastructureToImplementApplicationPortWithoutBeingFlagged() throws Exception {
        Map<String, Path> modules = new LinkedHashMap<>();
        modules.put("robot-application/demo-application", compileModule(
                temp.resolve("compiled"), "robot-application/demo-application", Map.of(
                        "DemoRepository.java", """
                                package fixture.app;
                                public interface DemoRepository { void save(); }
                                """), List.of()));
        modules.put("robot-infrastructure/demo-infrastructure", compileModule(
                temp.resolve("compiled"), "robot-infrastructure/demo-infrastructure", Map.of(
                        "DemoMySqlRepository.java", """
                                package fixture.mysql;
                                import fixture.app.DemoRepository;
                                public class DemoMySqlRepository implements DemoRepository {
                                    @Override public void save() {}
                                }
                                """), List.of(modules.get("robot-application/demo-application"))));

        ProductionImage image = ProductionImage.load(modules);
        assertThat(ArchitectureRuleSet.analyze(image)).isEmpty();

        writePom(temp.resolve("pom.xml"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId><artifactId>fixture-root</artifactId><version>1</version>
                  <packaging>pom</packaging>
                  <modules>
                    <module>robot-application/demo-application</module>
                    <module>robot-infrastructure/demo-infrastructure</module>
                  </modules>
                </project>
                """);
        writePom(temp.resolve("robot-application/demo-application/pom.xml"),
                modulePom("demo-application", ""));
        writePom(temp.resolve("robot-infrastructure/demo-infrastructure/pom.xml"), modulePom(
                "demo-infrastructure", """
                        <dependency><groupId>com.robot.inspect</groupId><artifactId>demo-application</artifactId></dependency>
                        """));
        assertThat(MavenDependencyRules.analyze(ProjectLayout.at(temp))).isEmpty();
    }

    private void assertGateIsRed(Map<ArchitectureFinding, Integer> findings) {
        assertThatThrownBy(() -> HistoricalRatchet.assertExact("fixture red gate", Map.of(), findings))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("ADDED");
    }

    private ProductionImage compileFixture(Map<String, Map<String, String>> sources) throws Exception {
        Map<String, Path> modules = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, String>> entry : sources.entrySet()) {
            modules.put(entry.getKey(), compileModule(temp.resolve("compiled"), entry.getKey(), entry.getValue(),
                    List.copyOf(modules.values())));
        }
        return ProductionImage.load(modules);
    }

    private Path compileModule(Path base, String module, Map<String, String> sources, List<Path> classpath)
            throws IOException {
        Path sourceRoot = base.resolve("sources/" + module.replace('/', '-'));
        Path output = base.resolve("classes/" + module.replace('/', '-'));
        Files.createDirectories(output);
        List<Path> files = new ArrayList<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = sourceRoot.resolve(source.getKey());
            Files.createDirectories(file.getParent());
            Files.writeString(file, source.getValue(), StandardCharsets.UTF_8);
            files.add(file);
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("Tests require a JDK, not a JRE");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager fileManager = compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            Iterable<? extends JavaFileObject> units = fileManager.getJavaFileObjectsFromPaths(files);
            List<String> options = new ArrayList<>();
            options.add("-d");
            options.add(output.toString());
            options.add("-classpath");
            List<String> paths = new ArrayList<>();
            paths.add(System.getProperty("java.class.path"));
            classpath.forEach(path -> paths.add(path.toString()));
            options.add(String.join(java.io.File.pathSeparator, paths));
            boolean compiled = Boolean.TRUE.equals(compiler.getTask(null, fileManager, diagnostics,
                    options, null, units).call());
            if (!compiled) {
                StringBuilder message = new StringBuilder("Fixture compilation failed");
                for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
                    message.append(System.lineSeparator()).append(diagnostic);
                }
                throw new AssertionError(message.toString());
            }
        }
        return output;
    }

    private static void writePom(Path path, String xml) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, xml, StandardCharsets.UTF_8);
    }

    private static String modulePom(String artifactId, String dependencies) {
        return """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.robot.inspect</groupId>
                  <artifactId>%s</artifactId>
                  <version>1</version>
                  <dependencies>%s</dependencies>
                </project>
                """.formatted(artifactId, dependencies);
    }
}
