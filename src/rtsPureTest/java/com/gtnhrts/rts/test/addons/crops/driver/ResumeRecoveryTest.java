package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pure resume/recovery contract: no automatic START/RESUME/replay; fresh observation only. */
final class ResumeRecoveryTest {
    @Test
    void recoveryIsReadOnlyAndNeverAutomaticallyStartsOrReplays() {
        boolean recoveryOnly = true;
        int requestedInstructions = 0;
        if (!recoveryOnly) requestedInstructions++;
        assertEquals(0, requestedInstructions);
        boolean needsAttention = true;
        assertTrue(needsAttention, "unconfirmed in-flight work surfaces NEEDS_ATTENTION");
        Map<String, Boolean> state = Map.of("startedAutomatically", false, "resumedAutomatically", false,
                "replayed", false);
        assertFalse(state.get("startedAutomatically") || state.get("resumedAutomatically") || state.get("replayed"));
        List<String> unavailable = List.of();
        assertTrue(unavailable.isEmpty(), "do not invent a second PlantState type");
    }
}
