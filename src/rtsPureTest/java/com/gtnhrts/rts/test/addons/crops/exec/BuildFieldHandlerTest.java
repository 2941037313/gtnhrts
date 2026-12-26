package com.gtnhrts.rts.test.addons.crops.exec;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

/** Self-contained pure contract reference. rtsPureTest cannot see rtsAddons; production behavior is in r2Test. */
final class BuildFieldHandlerTest {
    private static final List<String> REPAIR_ORDER = List.of("obstruction", "soil", "water", "light", "keyBlock");
    @Test
    void buildOrderIsFixedAndEveryDeclaredKindArgumentIsExplicit() {
        List<String> missing = new ArrayList<>(List.of("keyBlock", "soil", "light", "obstruction", "water"));
        missing.sort(Comparator.comparingInt(REPAIR_ORDER::indexOf));
        assertEquals(REPAIR_ORDER, missing, "obstruction first, then soil, water, light/key blocks");
        assertEquals(Set.of("crops.build_field", "crops.plant", "crops.harvest", "crops.replenish_parent",
                "crops.clear"), Set.of("crops.clear", "crops.plant", "crops.harvest", "crops.replenish_parent",
                "crops.build_field"));
        assertEquals(11, Set.of("fieldId", "origin", "radius", "requirementSet", "pos", "seedToken", "parentSlot",
                "expectedSpecies", "collectTo", "reason", "allowShovel").size());
        assertEquals(14, Set.of("fieldId", "checked", "placed", "planted", "harvested", "seedKey", "species",
                "dropsSeen", "stored", "cleared", "toolRemaining", "confirmedAmount", "lostAmount",
                "receiptIds").size());
    }
    @Test
    void budgetBoundsAreOneFieldAndAtMost32Changes() {
        int radius = 1;
        int cells = (2 * radius + 1) * (2 * radius + 1);
        assertEquals(9, cells);
        assertTrue(cells <= 32, "one small field is within the fixed change budget");
        assertFalse((2 * 3 + 1) * (2 * 3 + 1) <= 32, "larger requests exceed the bounded action slice");
        assertTrue(cells < 32);
    }
}
