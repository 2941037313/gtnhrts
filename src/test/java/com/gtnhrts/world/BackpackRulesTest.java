package com.gtnhrts.world;

import org.junit.jupiter.api.Test;

import static com.gtnhrts.world.BackpackRules.*;
import static org.junit.jupiter.api.Assertions.*;

class BackpackRulesTest {
    private static final String SMALL = "Backpack:backpack@1", LARGE = "Backpack:backpack@2";

    @Test void personalVetoesEveryUseAndRestoringKeepsIndividualChoices() {
        var settings = new BackpackRules().toggle(SMALL, MINE).toggle(SMALL, PRIVATE);
        var loaded = new BackpackRules(settings.save());
        for (int use : new int[]{0, CRAFT, MINE}) assertFalse(loaded.allows(SMALL, use));
        assertTrue(loaded.allows(LARGE, MINE));
        assertTrue(loaded.allows(LARGE, CRAFT));
        var restored = loaded.toggle(SMALL, PRIVATE);
        assertTrue(restored.allows(SMALL, CRAFT));
        assertFalse(restored.allows(SMALL, MINE));
    }

    @Test void sortingAndDisablingSurviveReloadWithoutOverwritingFlags() {
        var settings = new BackpackRules(SMALL + "|6", LARGE + "|4");
        var sorted = settings.withOrder(settings.order.move(LARGE, SMALL).toggle(SMALL));
        var loaded = new BackpackRules(sorted.save());
        assertEquals(LARGE, loaded.order.models().get(0));
        assertTrue(loaded.allows(LARGE, MINE));
        assertFalse(loaded.allows(LARGE, CRAFT));
        assertFalse(loaded.allows(SMALL, 0));
        assertTrue(loaded.withOrder(loaded.order.toggle(SMALL)).allows(SMALL, CRAFT));
        assertFalse(loaded.allows(null, CRAFT));
    }
}
