package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TransferLoopGuardTest {
    private static final BlockPos3 CHEST = new BlockPos3(90, 66, -183);
    private static final ItemKey CELL = ItemKey.of("gregtech:gt.metaitem.01", 32407, "大型铝流体单元");
    private final TransferLoopGuard guard = new TransferLoopGuard();

    @Test void thirdRoundStopsInEitherDirectionAndRealProgressResetsIt() {
        for (boolean startsWithFetch : new boolean[]{true, false}) {
            guard.progress();
            for (int i = 0; i < 10; i++) {
                if (i == 4) guard.progress();
                boolean fetch = (i % 2 == 0) == startsWithFetch;
                var reason = guard.record(CHEST, fetch, fetch ? Map.of() : Map.of(CELL, 1),
                        fetch ? Map.of(CELL, 1) : Map.of());
                if (i < 9) assertNull(reason);
                else {
                    assertTrue(reason.contains("无进展循环"));
                    assertTrue(reason.contains("大型铝流体单元"));
                }
            }
        }
    }

    @Test void multiChestSweepAndRepeatedPartialWithdrawalsKeepMakingProgress() {
        var bag = new HashMap<ItemKey, Integer>();
        for (int i = 0; i < 40; i++) {
            var before = Map.copyOf(bag);
            bag.merge(i < 10 ? ItemKey.of("test:input", i) : CELL, 1, Integer::sum);
            assertNull(guard.record(i < 10 ? new BlockPos3(i, 0, 0) : CHEST, true, before, bag));
        }
    }

    @Test void crossChestClosedCycleTripsOnlyAfterTwelveActions() {
        for (int i = 1; i <= 13; i++) {
            boolean fetch = i % 2 == 1;
            var reason = guard.record(fetch ? CHEST : new BlockPos3(1, 2, 3), fetch,
                    fetch ? Map.of() : Map.of(CELL, 1), fetch ? Map.of(CELL, 1) : Map.of());
            assertEquals(i == 13, reason != null);
        }
    }

    @Test void splitStackAndParallelDrainsNeverDoubleAllocate() {
        var cargo = new DrainCargo();
        cargo.add(35, 3, 2, (key, need) -> new DrainCargo.Fit(Math.min(1000, need), 1));
        var demand = Map.of(ItemKey.fluid("molten.steel"), 1296);
        assertEquals(1, cargo.allocate(demand));
        assertEquals(Map.of(35, 2), cargo.reserved());
        assertFalse(DrainCargo.canCollect(0, 1));
        assertEquals(-1, cargo.allocate(demand));
    }
}
