package com.gtnhrts.rts.test.autocore.production.line;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.autocore.production.line.PassiveLineGuard;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P070 pure passive-line guard: never predictable, supply, inventory, batch or completion. */
final class PassiveLineGuardTest {
    private static final PassiveLine LINE = new PassiveLine("line-passive", "recipe:passive",
            List.of(LineTestSupport.KI), false);

    @Test
    void passiveIsAlwaysNonPredictableAndReadOnlyObservationIsAllowed() {
        assertFalse(LINE.predictable());
        assertFalse(PassiveLineGuard.predictable(LINE));
        PassiveLineGuard.Decision observation = PassiveLineGuard.observe(LINE);
        assertTrue(observation.allowed());
        assertEquals("", observation.blockerCode());
        assertFalse(observation.predictable());
        assertEquals("read-only-observation", observation.reason());
        assertTrue(PassiveLineGuard.evaluate(LINE, PassiveLineGuard.Use.OBSERVATION, false).allowed());
        assertThrows(IllegalArgumentException.class,
                () -> new PassiveLine("line-passive", "recipe:passive", List.of(LineTestSupport.KI), true),
                "C05 passive line cannot be constructed predictable=true");
    }

    @Test
    void anySupplyInventoryBatchCompletionOrPredictionUseIsRejected016() {
        for (PassiveLineGuard.Use use : List.of(PassiveLineGuard.Use.SUPPLY, PassiveLineGuard.Use.INVENTORY,
                PassiveLineGuard.Use.PLANNED_BATCH, PassiveLineGuard.Use.COMPLETION_CONDITION,
                PassiveLineGuard.Use.PREDICTION)) {
            PassiveLineGuard.Decision rejected = PassiveLineGuard.evaluate(LINE, use, false);
            assertFalse(rejected.allowed(), use.name());
            assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED, rejected.blockerCode(), use.name());
            assertFalse(rejected.predictable(), use.name());
            assertTrue(rejected.reason().contains("passive-not-"), use.name());
        }
        PassiveLineGuard.Decision claimed = PassiveLineGuard.evaluate(LINE, PassiveLineGuard.Use.OBSERVATION, true);
        assertFalse(claimed.allowed(), "even observation may not claim predicted passive output");
        assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED, claimed.blockerCode());
        assertFalse(claimed.predictable());
    }

    @Test
    void passiveObservationsNeverBecomeConfirmedStockOrAvailableSupply() {
        Map<String, Integer> observed = Map.of(LineTestSupport.KI, 64, LineTestSupport.KD, 7);
        Map<String, Integer> stock = PassiveLineGuard.confirmedStock(LINE, observed);
        assertTrue(stock.isEmpty());
        assertEquals(Map.of(), stock);
        assertThrows(UnsupportedOperationException.class, () -> stock.put(LineTestSupport.KI, 1));
        assertEquals(64, observed.get(LineTestSupport.KI), "the input observation itself is not mutated");
        assertThrows(NullPointerException.class, () -> PassiveLineGuard.evaluate(null,
                PassiveLineGuard.Use.OBSERVATION, false));
        assertThrows(NullPointerException.class, () -> PassiveLineGuard.evaluate(LINE, null, false));
        assertThrows(IllegalArgumentException.class, () -> new PassiveLineGuard.Decision(false, "", false, "x"));
        assertThrows(IllegalArgumentException.class, () -> new PassiveLineGuard.Decision(true,
                PassiveLineGuard.PASSIVE_LINE_EXPECTED, false, "x"));
        assertThrows(IllegalArgumentException.class, () -> new PassiveLineGuard.Decision(true, "", true, "x"));
    }
}
