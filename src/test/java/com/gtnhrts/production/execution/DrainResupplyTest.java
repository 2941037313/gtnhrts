package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DrainResupplyTest {
    private static final ItemKey CELL = ItemKey.of("IC2:itemFluidCell", 0);
    private static final BlockPos3 MACHINE = new BlockPos3(0, 64, 0);
    private static final BlockPos3 CLOSE = new BlockPos3(1, 64, 0);
    private static final BlockPos3 FAR = new BlockPos3(9, 64, 0);

    @Test
    void fiftyBucketsPreferASubstantialRefillThenAnEmptyTankThenUniversalCells() {
        long cell = DrainResupply.rank(false, false, true, 1000, 50_000);
        long empty = DrainResupply.rank(true, false, false, 50_000, 50_000);
        long same = DrainResupply.rank(true, true, false, 40_000, 50_000);
        assertTrue(same > empty && empty > cell && cell > 0);
        assertTrue(DrainResupply.rank(true, true, false, 50_000, 50_000) > same);
        assertTrue(empty > DrainResupply.rank(true, false, false, 8_000, 50_000));
        assertTrue(cell > DrainResupply.rank(false, false, false, 1000, 50_000));
    }

    @Test
    void fullTinyOrImpossibleRefillsAreNotCandidates() {
        assertEquals(0, DrainResupply.rank(true, true, false, 0, 50_000));
        assertEquals(0, DrainResupply.rank(true, true, false, 500, 50_000));
        assertEquals(0, DrainResupply.rank(false, true, false, 500, 800));
        assertEquals(0, DrainResupply.rank(true, false, false, 501, 500));
        assertTrue(DrainResupply.rank(true, true, false, Integer.MAX_VALUE, Integer.MAX_VALUE) > 0);
    }

    @Test
    void oldOutputIsPackedSeparatelyFromTheCurrentBatch() {
        assertEquals(5, DrainResupply.target(3200, 1000, true, true, 1000));
        assertEquals(3, DrainResupply.target(1200, 1000, true, true, 1000));
        assertEquals(2, DrainResupply.target(200, 800, true, true, 1000));
        assertEquals(1, DrainResupply.target(200, 800, false, true, 1000));
        assertEquals(2, DrainResupply.target(1200, 1000, false, true, 1000));
        assertEquals(32, DrainResupply.target(Integer.MAX_VALUE, Integer.MAX_VALUE, true, true, 1000));
    }

    @Test
    void fixedCellsUseTheRegisteredVolumeForMoltenMaterials() {
        assertEquals(1, DrainResupply.target(144, 0, true, false, 144));
        assertEquals(4, DrainResupply.target(576, 0, false, false, 144));
        assertEquals(5, DrainResupply.target(144, 576, true, false, 144));
        assertEquals(0, DrainResupply.target(143, 0, false, false, 144));
        assertEquals(0, DrainResupply.target(144, 0, false, false, 0));
    }

    @Test
    void aBucketDoesNotHelpWhenOnlyAnOldRemainderBlocksLoading() {
        assertEquals(0, DrainResupply.target(200, 3000, true, false, 1000));
        assertEquals(0, DrainResupply.target(999, 0, false, false, 1000));
        assertEquals(1, DrainResupply.target(1200, 0, true, false, 1000));
        assertEquals(1, DrainResupply.target(200, 0, true, true, 1000));
        assertEquals(0, DrainResupply.target(0, 2000, true, true, 1000));
    }

    @Test
    void waitOnlyIfRunningAndTheCurrentBatchCanStillReachAFullBucket() {
        assertTrue(DrainResupply.waitForFullCell(200, 1000, true, 1000));
        assertFalse(DrainResupply.waitForFullCell(200, 1000, false, 1000));
        assertFalse(DrainResupply.waitForFullCell(200, 200, true, 1000));
        assertFalse(DrainResupply.waitForFullCell(200, 1000, true, 500));
        assertFalse(DrainResupply.waitForFullCell(1000, 1000, true, 1000));
    }

    @Test
    void fetchingAcrossStoresRespectsReservedCellsAndSkipsTheOutputPort() {
        var stock = Map.of(MACHINE, Map.of(CELL, 99), CLOSE, Map.of(CELL, 2), FAR, Map.of(CELL, 5));
        assertEquals(new DrainResupply.Choice(FAR, CELL, 3),
                DrainResupply.choose(stock, Map.of(CELL, 4), Map.of(), MACHINE, MACHINE, CELL, 6));
        assertEquals(new DrainResupply.Choice(CLOSE, CELL, 1),
                DrainResupply.choose(stock, Map.of(CELL, 1), Map.of(CELL, Set.of(FAR)), MACHINE, MACHINE, CELL, 6));
        assertNull(DrainResupply.choose(stock, Map.of(CELL, 7), Map.of(), MACHINE, MACHINE, CELL, 6));
        assertNull(DrainResupply.choose(stock, Map.of(), Map.of(CELL, Set.of(CLOSE, FAR)), MACHINE, MACHINE, CELL, 6));
    }

    @Test
    void wirelessAeIsPreferredOnlyIfItCanSupplyTheSameNumber() {
        var wireless = WorldStation.AE2_WIRELESS_POS;
        var stock = Map.of(wireless, Map.of(CELL, 1), CLOSE, Map.of(CELL, 2));
        assertEquals(wireless, DrainResupply.choose(stock, Map.of(), Map.of(), MACHINE, MACHINE, CELL, 1).source());
        assertEquals(CLOSE, DrainResupply.choose(stock, Map.of(), Map.of(), MACHINE, MACHINE, CELL, 2).source());
    }

    @Test
    void fetchFixedCellsFirstSoTheOnlyUniversalCellSurvivesTheRoundTrip() {
        var fixed = ItemKey.of("IC2:itemCellEmpty", 0);
        assertEquals(fixed, DrainResupply.candidates(CELL, 1200, 1000).get(0));
        assertEquals(fixed, DrainResupply.candidates(CELL, 1000, 200).get(0));
        assertEquals(CELL, DrainResupply.candidates(CELL, 200, 1000).get(0));
        assertEquals(CELL, DrainResupply.candidates(CELL, 2000, 1000).get(0));
        assertTrue(DrainResupply.candidates(CELL, 1200, 1000).contains(CELL));
    }

    @Test
    void aSingleFreeSlotMustAccommodateBothTheEmptyAndTheFilledContainer() {
        assertEquals(0, DrainResupply.batchLimit(0, 64));
        assertEquals(1, DrainResupply.batchLimit(1, 64));
        assertEquals(1, DrainResupply.batchLimit(1, 1));
        assertEquals(1, DrainResupply.batchLimit(2, 1));
        assertEquals(16, DrainResupply.batchLimit(2, 16));
    }

    @Test
    void stopAfterBoundedRetriesButAcceptLastConfirmedFetchAndResetOnDrain() {
        var budget = new DrainResupply.Budget();
        budget.revisit();
        for (int attempt = 0; attempt < 8; attempt++) assertTrue(budget.beginFetch());
        assertFalse(budget.beginFetch());
        assertFalse(budget.stalled(), "A confirmed final fetch can still go back to the machine");
        budget.revisit();
        budget.revisit();
        budget.revisit();
        assertTrue(budget.stalled());
        budget.reset();
        assertTrue(budget.beginFetch());
        assertFalse(budget.stalled());
        var supply = new DrainResupply();
        assertTrue(supply.mayRecycle());
        assertFalse(supply.mayRecycle());
        supply.resetAttempts();
        assertTrue(supply.mayRecycle());
    }
}
