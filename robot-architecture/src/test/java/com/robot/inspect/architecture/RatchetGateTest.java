package com.robot.inspect.architecture;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RatchetGateTest {
    private static final ArchitectureFinding JDBC_CALL = ArchitectureFinding.of(
            ArchitectureRuleSet.DIRECT_PERSISTENCE, "robot-platform", "com.example.Legacy",
            "method:load()", "org.springframework.jdbc.core.JdbcTemplate#update(java.lang.String)");

    @Test
    void exactBaselinePasses() {
        HistoricalRatchet.assertExact("exact", Map.of(JDBC_CALL, 1), Map.of(JDBC_CALL, 1));
    }

    @Test
    void addedDebtFailsWithoutWildcardMatching() {
        assertThatThrownBy(() -> HistoricalRatchet.assertExact("added", Map.of(), Map.of(JDBC_CALL, 1)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("ADDED")
                .hasMessageContaining(JDBC_CALL.key());
    }

    @Test
    void addingOneJdbcCallInsideAnAlreadyLegacyMethodFails() {
        assertThatThrownBy(() -> HistoricalRatchet.assertExact(
                "expanded", Map.of(JDBC_CALL, 1), Map.of(JDBC_CALL, 2)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("EXPANDED")
                .hasMessageContaining("baseline=1, actual=2");
    }

    @Test
    void fixedDebtMustBeDeletedFromTheBaseline() {
        assertThatThrownBy(() -> HistoricalRatchet.assertExact(
                "stale", Map.of(JDBC_CALL, 1), Map.of()))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("STALE")
                .hasMessageContaining("baseline=1, actual=0");
    }

    @Test
    void shrinkingOneMemberStillRequiresAnExactBaselineUpdate() {
        var changes = HistoricalRatchet.compare(Map.of(JDBC_CALL, 2), Map.of(JDBC_CALL, 1));
        assertThat(changes).singleElement().satisfies(change -> {
            assertThat(change.kind()).isEqualTo("SHRUNK");
            assertThat(change.allowed()).isEqualTo(2);
            assertThat(change.actual()).isEqualTo(1);
        });
    }
}
