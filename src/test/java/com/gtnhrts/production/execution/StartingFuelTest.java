package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.MachineProcessAction.FurnaceFuelLogic;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StartingFuelTest {
    @Test void firstOvenBorrowsOnlySpaceItCanUse() {
        assertEquals(1, StartingFuel.topUp(6, 2, 64, 0, 200, 300));
        assertEquals(1, StartingFuel.topUp(6, 1, 64, 0, 200, 300));
        assertEquals(0, StartingFuel.topUp(6, 0, 64, 0, 200, 300));
        assertEquals(1, StartingFuel.topUp(6, 0, 64, 1, 200, 300));
        assertEquals(0, StartingFuel.topUp(6, 1, 64, 0, 200, 0));
    }

    @Test void canUseUnreservedWoodForTheFirstSmeltButPrefersCoal() {
        var log = ItemKey.of("minecraft:log", 1);
        var near = new BlockPos3(1, 0, 0);
        var far = new BlockPos3(12, 0, 0);
        var wood = Map.of(near, Map.of(log, 4));
        assertEquals(new StartingFuel(near, log, 1), StartingFuel.choose(wood, Map.of(), FEET, 200, k -> 300));
        assertNull(StartingFuel.choose(wood, Map.of(log, 4), FEET, 200, k -> 300));
        assertEquals(new StartingFuel(far, COAL, 1), StartingFuel.choose(
                Map.of(near, Map.of(log, 4), far, Map.of(COAL, 1)), Map.of(), FEET, 200, k -> 300));
    }

    private static final BlockPos3 FEET = new BlockPos3(0, 68, 0);
    private static final ItemKey COAL = ItemKey.of("minecraft:coal", 0);
    private static final ItemKey CHARCOAL = ItemKey.of("minecraft:coal", 1);

    @Test void signalOnlyAfterSyncBeforeAnyInputAndOnlyOnce() {
        assertEquals(0, FurnaceFuelLogic.startingShortage(200, true, false, 9));
        assertEquals(200, FurnaceFuelLogic.startingShortage(200, true, false, 10));
        assertEquals(0, FurnaceFuelLogic.startingShortage(0, true, false, 10));
        assertEquals(0, FurnaceFuelLogic.startingShortage(200, false, false, 10));
        assertEquals(0, FurnaceFuelLogic.startingShortage(200, true, true, 10));
    }

    @Test void onlyUseTheUnreservedSurplusAndRoundUpToTheFirstSmelt() {
        var chest = FEET.offset(3,0,0);
        var stock = Map.of(chest, Map.of(COAL, 3));
        assertEquals(new StartingFuel(chest, COAL, 2), StartingFuel.choose(stock, Map.of(COAL, 1), FEET, 1601, k -> 1600));
        assertNull(StartingFuel.choose(stock, Map.of(COAL, 2), FEET, 1601, k -> 1600));
        assertNull(StartingFuel.choose(stock, Map.of(ItemKey.of("minecraft:coal", ItemKey.WILDCARD_META), 3), FEET, 200, k -> 1600));
    }

    @Test void skipUnavailableAndValuableItemsAndPreferNearestSafeSource() {
        var near = FEET.offset(1,0,0);
        var far = FEET.offset(6,0,0);
        var stock = Map.of(near, Map.of(CHARCOAL, 10), far, Map.of(COAL, 4));
        assertEquals(new StartingFuel(near, CHARCOAL, 1), StartingFuel.choose(stock, Map.of(), FEET, 200, k -> 1600));
        assertTrue(FurnaceFuelLogic.coalFuel(ItemKey.of("Railcraft:fuel.coke")));
        assertNull(StartingFuel.choose(stock, Map.of(), FEET, 200, k -> 0));
        assertNull(StartingFuel.choose(Map.of(near, Map.of(ItemKey.of("minecraft:blaze_rod"), 5,
                ItemKey.of("test:precious_coal_tool"), 3)), Map.of(), FEET, 200, k -> 1600));
        assertNull(StartingFuel.choose(Map.of(), Map.of(), FEET, 200, k -> 1600));
    }
}
