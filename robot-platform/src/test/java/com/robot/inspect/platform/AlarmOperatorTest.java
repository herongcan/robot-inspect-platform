package com.robot.inspect.platform;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import static com.robot.inspect.alarm.application.AlarmEngine.Operator.*;
import static org.junit.jupiter.api.Assertions.*;

class AlarmOperatorTest {
    @Test
    void exactThresholdDistinguishesStrictAndInclusiveOperators() {
        assertFalse(GT.matches(0));
        assertTrue(GTE.matches(0));
        assertFalse(LT.matches(0));
        assertTrue(LTE.matches(0));
        assertTrue(EQ.matches(0));
        assertFalse(NE.matches(0));
    }

    @Test
    void recoveryThresholdMustPointAwayFromTrigger() {
        var threshold = BigDecimal.valueOf(50);
        var lower = BigDecimal.valueOf(45);
        assertTrue(GTE.validRecovery(threshold,lower));
        assertFalse(LTE.validRecovery(threshold,lower));
        assertFalse(EQ.validRecovery(threshold,lower));
        assertTrue(NE.validRecovery(threshold,null));
    }
}
