package com.gtnhrts.features.thaumcraft;

import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge;
import com.gtnhrts.compat.thaumcraft.ThaumcraftMagicBridge.AlembicSnapshot;
import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DistillationDemandTest {
    @Test
    void coversAllRequestedAspectsAndCountsOnlyTheMissingRemainder() {
        var stock = Map.of(jar("aer", 2), 2, jar("terra", 8), 1, jar("ignis", 30), 1);
        var demand = DistillationDemand.from(Map.of("aer", 10, "terra", 7, "victus", 2), stock, Set.of(),
                List.of(new AlembicSnapshot(null, "aer", 4, 32, true),
                        new AlembicSnapshot(null, "victus", 3, 32, true)));
        assertEquals(Map.of("aer", 6, "victus", 2), demand.toBottle());
        assertEquals(Map.of("aer", 2), demand.toDistill());
    }

    @Test
    void inaccessibleJarsDoNotContributeAndLargeStoresCannotOverflow() {
        ItemKey denied = jar("aer", 2);
        var demand = DistillationDemand.from(Map.of("aer", 4, "terra", 8),
                Map.of(denied, 10, jar("terra", 64), Integer.MAX_VALUE), Set.of(denied), List.of());
        assertEquals(Map.of("aer", 4), demand.toBottle());
        assertEquals(demand.toBottle(), demand.toDistill());
        assertTrue(DistillationDemand.from(Map.of("aer", 4), Map.of(denied, 2),
                Set.of(), List.of()).toDistill().isEmpty());
    }

    private static ItemKey jar(String tag, int amount) {
        return ItemKey.of(ThaumcraftMagicBridge.FILLED_JAR_ID + "#jar=" + tag + "=" + amount, 0);
    }
}
