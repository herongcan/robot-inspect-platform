package com.robot.inspect.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductionArchitectureGateTest {
    @Test
    void productionBytecodeMatchesHistoricalRatchet() throws IOException, URISyntaxException {
        ProjectLayout layout = ProjectLayout.at(ProjectLayout.findCurrentRoot());
        ProductionImage image = ProductionImage.load(layout);
        assertThat(image.moduleByClass()).as("production class files were located").isNotEmpty();
        assertThat(image.classes())
                .as("all located production classes were imported")
                .extracting(com.tngtech.archunit.core.domain.JavaClass::getName)
                .containsAll(image.moduleByClass().keySet());
        Map<ArchitectureFinding, Integer> actual = ArchitectureRuleSet.analyze(image);
        Map<ArchitectureFinding, Integer> baseline = HistoricalRatchet.read(resource(
                "/architecture/bytecode-ratchet-aec95d7.tsv"));

        HistoricalRatchet.assertExact("Production bytecode architecture ratchet", baseline, actual);
    }

    private static Path resource(String name) throws URISyntaxException {
        return Path.of(ProductionArchitectureGateTest.class.getResource(name).toURI());
    }
}
