package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.actions.CastingTables.Available;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CastingTablesTest {
    private final ItemKey ingot = ItemKey.of("TConstruct:metalPattern", 0);
    private final IngredientSpec mold = IngredientSpec.nonConsumedCatalyst(ingot);
    private final BlockPos3 controller = new BlockPos3(20, 65, 20);
    private final Available primary = table(0, controller, ingot);

    private Available table(int x, BlockPos3 owner, ItemKey setup) {
        var pos = controller.offset(x, 0, -2);
        return new Available(WorldStation.ticCastingTable(pos, owner, pos.up()), setup);
    }

    @Test void onlyDistinctTablesOnThePlannedControllerAndWithTheRightCast() {
        var secondary = table(1, controller, ingot);
        var mixed = List.of(secondary, primary, table(2, controller, ItemKey.of("TConstruct:metalPattern", 4)),
                table(3, controller.offset(1, 0, 0), ingot), table(1, controller, ingot),
                new Available(WorldStation.ticCastingBasin(controller.down(), controller, controller), null));
        assertEquals(List.of(primary, secondary), CastingTables.select(primary.station(), mixed, mold, 10, 6));
        assertEquals(List.of(primary), CastingTables.select(primary.station(), mixed, mold, 0, 1));
        assertTrue(CastingTables.select(primary.station(), List.of(secondary), mold, 0, 2).isEmpty());
    }

    @Test void preinstalledCastsComeBeforeEmptyTablesAndEachSpareIsReservedOnce() {
        var first = table(0, controller, null);
        var second = table(1, controller, null);
        var third = table(2, controller, null);
        var fourth = table(3, controller, ingot);
        var all = List.of(first, second, third, fourth);
        assertEquals(List.of(first, fourth), CastingTables.select(first.station(), all, mold, 1, 5));
        var assignments = CastingTables.select(first.station(), all, mold, 2, 5);
        assertEquals(List.of(first, fourth, second), assignments);
        assertTrue(assignments.get(0).liveStation().setup.supplies().isEmpty());
        assertEquals(List.of(ingot), assignments.get(1).liveStation().setup.supplies());
        // No temporary hotbar slot is available. Use the installed cast without displacing a tool.
        assertEquals(List.of(fourth), CastingTables.select(first.station(), all, mold, 0, 2));
        assertEquals(List.of(first, second, third), CastingTables.select(first.station(), all, null, 0, 4));
    }

    @Test void neverRoundsUpExtraMetalAndNeverAllocatesAnEmptyLane() {
        for (int count = 2; count < 300; count++) {
            for (int size = 2; size <= Math.min(count, 12); size++) {
                int total = 0;
                for (int lane = 0; lane < size; lane++) {
                    int share = CastingTables.share(count, size, lane);
                    assertTrue(share >= 1 && share <= (count + size - 1) / size);
                    total += share;
                }
                assertEquals(count, total);
            }
        }
        assertEquals(715827883, CastingTables.share(Integer.MAX_VALUE, 3, 0));
    }
}
