package com.robot.inspect.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MavenDependencyGateTest {
    @Test
    void mavenDependenciesMatchHistoricalRatchetAndStayAcyclic() throws IOException, URISyntaxException {
        ProjectLayout layout = ProjectLayout.at(ProjectLayout.findCurrentRoot());
        Map<ArchitectureFinding, Integer> actual = MavenDependencyRules.analyze(layout);
        Map<ArchitectureFinding, Integer> baseline = HistoricalRatchet.read(resource(
                "/architecture/maven-ratchet-aec95d7.tsv"));

        HistoricalRatchet.assertExact("Maven dependency architecture ratchet", baseline, actual);
        assertThat(actual.keySet())
                .as("module cycle findings must remain empty")
                .noneMatch(finding -> finding.rule().equals(MavenDependencyRules.MODULE_CYCLE));
    }

    private static Path resource(String name) throws URISyntaxException {
        return Path.of(MavenDependencyGateTest.class.getResource(name).toURI());
    }
}
