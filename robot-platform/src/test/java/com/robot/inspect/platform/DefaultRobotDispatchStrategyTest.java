package com.robot.inspect.platform;

import com.robot.inspect.command.application.DefaultRobotDispatchStrategy;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DefaultRobotDispatchStrategyTest {
    @Test
    void knownFixtureAndUnknownDistanceHaveReproducibleScores() {
        var strategy = new DefaultRobotDispatchStrategy(.35, .25, .25, .15);
        assertEquals(.6125, strategy.score(3, 80, 1, 1), 1e-9);
        assertEquals(.525, strategy.score(Double.POSITIVE_INFINITY, 80, 1, 1), 1e-9);
        assertTrue(strategy.score(0, 80, 1, 1) > strategy.score(3, 80, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new DefaultRobotDispatchStrategy(1, 1, 0, 0));
    }
}
