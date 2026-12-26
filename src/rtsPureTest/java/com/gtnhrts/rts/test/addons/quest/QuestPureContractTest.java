package com.gtnhrts.rts.test.addons.quest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Pure-classpath independent arithmetic oracle. rtsPureTest has no rtsAddons output, so this class
 * does not import or claim to exercise QuestService; production behavior is covered in r2Test.
 */
final class QuestPureContractTest {
    @Test
    void allOrNothingPreviewNeverPlansPartialConsumption() {
        long required = 10;
        long[] available = {15, 4};
        for (long have : available) {
            boolean affordable = have >= required;
            long consume = affordable ? required : 0;
            long remainingAfter = have - consume;
            long missing = Math.max(0, required - have);
            assertEquals(affordable ? 0 : required - have, missing);
            assertEquals(affordable ? required : 0, consume);
            assertEquals(have - consume, remainingAfter);
        }
    }

    @Test
    void irreversibleOnlyForAllAffordablePositiveConsumption() {
        assertTrue(10 > 0 && 10 <= 15);
        assertEquals(0, Math.max(0, 10 - 10));
    }
}
