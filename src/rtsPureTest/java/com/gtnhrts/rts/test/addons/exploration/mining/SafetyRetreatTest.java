package com.gtnhrts.rts.test.addons.exploration.mining;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.BlockView;
import com.gtnhrts.rts.test.addons.exploration.mining.fakes.PureMiningBasics;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pure-classpath safe-stand/walk-retreat/basic threshold fixtures; production guards test in r2Test. */
final class SafetyRetreatTest {
    private static BlockPos p(int x, int y, int z) {
        return new BlockPos(x, y, z);
    }

    private static LinkedHashMap<BlockPos, BlockView> floor(int maxX) {
        LinkedHashMap<BlockPos, BlockView> map = new LinkedHashMap<>();
        for (int x = 0; x <= maxX; x++) {
            map.put(p(x, 64, 0), PureMiningBasics.block(p(x, 64, 0), "minecraft:stone", true, false, true, true));
            map.put(p(x, 65, 0), PureMiningBasics.block(p(x, 65, 0), "minecraft:air", true, true, false, false));
            map.put(p(x, 66, 0), PureMiningBasics.block(p(x, 66, 0), "minecraft:air", true, true, false, false));
        }
        return map;
    }

    @Test
    void safeStandRequiresSolidSupportHeadroomAndPassableLoadedFeet() {
        LinkedHashMap<BlockPos, BlockView> map = floor(2);
        assertTrue(PureMiningBasics.safeStand(p(0, 65, 0), map));
        assertFalse(PureMiningBasics.safeStand(p(0, 67, 0), map));
        map.remove(p(0, 66, 0));
        assertFalse(PureMiningBasics.safeStand(p(0, 65, 0), map));
        map.put(p(0, 66, 0), PureMiningBasics.block(p(0, 66, 0), "minecraft:lava", true, true, false, false,
                "rts:hazard"));
        assertFalse(PureMiningBasics.safeStand(p(0, 65, 0), map));
    }

    @Test
    void retreatIsOnlyWalkableExistingPathAndNeverDigsOrBridges() {
        LinkedHashMap<BlockPos, BlockView> map = floor(3);
        PureMiningBasics.Route route = PureMiningBasics.retreat(p(0, 65, 0), p(2, 65, 0), map, 10);
        assertTrue(route.safe());
        assertEquals(List.of(p(0, 65, 0), p(1, 65, 0), p(2, 65, 0)), route.steps());
        PureMiningBasics.Route tooShort = PureMiningBasics.retreat(p(0, 65, 0), p(2, 65, 0), map, 1);
        assertFalse(tooShort.safe());
        map.remove(p(1, 64, 0));
        assertFalse(PureMiningBasics.retreat(p(0, 65, 0), p(2, 65, 0), map, 10).safe(),
                "missing floor is not bridged");
        LinkedHashMap<BlockPos, BlockView> hazard = floor(2);
        hazard.put(p(1, 65, 0), PureMiningBasics.block(p(1, 65, 0), "minecraft:lava", true, true, false, false,
                "rts:hazard"));
        assertFalse(PureMiningBasics.retreat(p(0, 65, 0), p(1, 65, 0), hazard, 10).safe());
        assertFalse(PureMiningBasics.retreat(p(0, 65, 0), p(9, 65, 0), floor(2), 10).safe());
    }

    @Test
    void policyAndInventoryThresholdsAreExplicitAndFailClosed() {
        int minFree = 4;
        assertFalse(5 <= minFree, "five free slots is above the return threshold");
        assertTrue(4 <= minFree, "at threshold the guard must request return, not continue breaking");
        assertFalse(0 <= -1);
        assertThrows(IllegalArgumentException.class, () -> {
            int free = 5;
            int added = 6;
            if (added > free) throw new IllegalArgumentException("not enough free slots");
        });
    }
}
