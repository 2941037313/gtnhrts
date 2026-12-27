package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.StageSupplies.FurnaceDemand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FurnaceDemandTest {
    @Test void coalReservedForTwoBurnsCannotAlsoSupplyARecipeIngredient() {
        var fuel = new StageSupplies.FurnaceFuel(1, 1);
        assertEquals(3, fuel.shoppingTarget(1, 1));
        assertEquals(2, ProductionJob.ShoppingSweepPolicy.computePreFetchQuantity(
                1, 0, fuel.shoppingTarget(1, 1), 2, 64, false, 1, 1));
        assertEquals(3, new StageSupplies.FurnaceFuel(2, 0).shoppingTarget(2, 1));
        assertEquals(5, new StageSupplies.FurnaceFuel(2, 0).shoppingTarget(5, 1));
        assertEquals(6, new StageSupplies.FurnaceFuel(0, 1).shoppingTarget(5, 1));
        assertEquals(Integer.MAX_VALUE, fuel.shoppingTarget(0, Integer.MAX_VALUE));
    }

    @Test void sharingAChestDoesNotShareBurnTimeBetweenOvens() {
        var wave = new FurnaceDemand(400, 400, 400, 400, 400, 400, 400, 400);
        assertEquals(2, wave.use(2, 1600));
        assertFalse(wave.supplied());
        assertEquals(6, wave.use(64, 1600));
        assertTrue(wave.supplied());
        assertEquals(0, wave.use(64, 1600));
    }

    @Test void separateLoadedFuelAndMixedPartialStacksAreCountedOnlyOnce() {
        var wave = new FurnaceDemand(0, 1800, 200, 0);
        assertEquals(1, wave.use(1, 1600));
        assertEquals(2, wave.use(7, 300));
        assertTrue(wave.supplied());
    }

    @Test void exactAmountsOverEightOvensDoNotClaimTheSurplus() {
        var wave = new FurnaceDemand(1600,1600,1600,1600,1600,1600,1600,1600);
        assertEquals(8, wave.use(12, 1600));
        assertTrue(wave.supplied());
    }

    @Test void remainingDemandSpansMultipleStacksWithoutRoundingDownOrOverflow() {
        var wave = new FurnaceDemand(Integer.MAX_VALUE, 1);
        assertEquals(0, wave.use(-1, 1));
        assertEquals(0, wave.use(5, 0));
        assertEquals(64, wave.use(64, 1));
        assertEquals(2, wave.use(64, Integer.MAX_VALUE));
        assertTrue(wave.supplied());
    }
}
