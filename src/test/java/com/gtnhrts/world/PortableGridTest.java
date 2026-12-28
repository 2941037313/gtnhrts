package com.gtnhrts.world;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.scheduling.policy.StationSelectionPolicy;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class PortableGridTest {
    private static final BlockPos3 FEET = new BlockPos3(0, 65, 0);

    @Test void discoveryDistinguishesHeldWornAndUnrelatedItems() {
        assertEquals(PortableGrid.HALO, PortableGrid.identify("Botania:craftingHalo", false));
        assertEquals(PortableGrid.AUTO_HALO, PortableGrid.identify("Botania:autocraftingHalo", false));
        assertEquals(PortableGrid.WORN, PortableGrid.identify("adventurebackpack:adventureBackpack", true));
        assertEquals(PortableGrid.BACKPACK, PortableGrid.identify("adventurebackpack:adventureBackpack", false));
        assertNull(PortableGrid.identify("Botania:craftingHalo", true));
        assertNull(PortableGrid.identify("adventurebackpack:adventureHat", false));
        assertNull(PortableGrid.identify("forestry:backpack", false));
    }

    @Test void onlyWritableMatrixAliasesCanReceiveCraftingClicks() {
        var grid = PortableGrid.WORN;
        var writable = List.of(65,66,67,73,74,75,81,82,83);
        int storage = 0;
        for (int index = 0; index < 54; index++) {
            if (PortableGrid.storageIndex(index)) storage++;
            assertEquals(index < 48 && !writable.contains(index + 36), PortableGrid.storageIndex(index));
        }
        assertEquals(39, storage);
        for (int i = 0; i < 9; i++) {
            assertEquals(writable.get(i), grid.inputSlot(i));
            assertEquals(i + 1, PortableGrid.HALO.inputSlot(i));
        }
        assertEquals(99, grid.resultSlot());
        assertEquals(0, PortableGrid.AUTO_HALO.resultSlot());
        assertFalse(grid.matchesWindow(PortableGrid.HALO_WINDOW));
        assertFalse(PortableGrid.HALO.matchesWindow(PortableGrid.BAG_WINDOW));
    }

    @Test void haloAimCentersTheWorkbenchSegmentAcrossYawWrap() {
        for (int yaw = -180; yaw < 180; yaw++) {
            float angle = (yaw + 450) % 360;
            float base = 720 - angle;
            float aim = PortableGrid.haloYaw(base);
            assertEquals(yaw, aim, .001f);
            assertEquals(15, 360 - ((aim + 450) % 360 - (360 - base)) + 15, .001f);
        }
        assertTrue(Float.isNaN(PortableGrid.haloYaw(0)));
        assertTrue(Float.isNaN(PortableGrid.haloYaw(Float.NaN)));
    }

    @Test void plannerAndLiveDispatchUseTheSameZeroWalkPriority() {
        var input = ItemKey.of("test:plate");
        var output = ItemKey.of("test:chest");
        var recipe = new RecipeStep("test:chest", RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table",
                0, -1, 1, List.of(IngredientSpec.consumed(input, 8)), null, true, output, 1, List.of());
        var table = WorldStation.tinkersCraftingStation(FEET);
        var wireless = WorldStation.aeTerminal(WorldStation.AE2_WIRELESS_POS, "ME", true).craftingView();
        for (var grid : PortableGrid.values()) {
            var station = grid.station(grid == PortableGrid.WORN ? 0 : 12, grid.name());
            assertEquals(grid, PortableGrid.at(station.pos));
            assertNotEquals(station.pos, grid.storage(station.pos.x));
            assertEquals(0, WorldStation.effectiveStorageDistSq(station.pos, FEET));
            var plan = ProductionPlanner.plan(output, 1, true, Map.of(input, 8), List.of(table, station),
                    key -> output.equals(key) ? List.of(recipe) : List.of());
            assertTrue(plan.success, plan.summary);
            var stage = plan.stages.get(0);
            assertEquals(station.pos, stage.station.pos);
            var worn = PortableGrid.WORN.station(0, "Worn");
            var held = PortableGrid.BACKPACK.station(20, "Held");
            assertSame(worn, StationSelectionPolicy.selectNearestNonMachineStation(
                    List.of(held, worn, station), stage, FEET, null, Set.of()));
            var all = List.of(table, station, wireless);
            assertSame(wireless, StationSelectionPolicy.selectNearestNonMachineStation(all, stage, FEET, null, Set.of()));
            assertSame(station, StationSelectionPolicy.selectNearestNonMachineStation(all, stage, FEET, null, Set.of(wireless.pos)));
            assertSame(table, StationSelectionPolicy.selectNearestNonMachineStation(all, stage, FEET, table.pos, Set.of()));
        }
    }
}
