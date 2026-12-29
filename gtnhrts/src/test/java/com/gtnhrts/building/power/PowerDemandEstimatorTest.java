package com.gtnhrts.building.power;

import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1（可选）：PowerDemandEstimator 用 RecipeStep.eut 代替旧的整档最坏上限；多方块走逐仓 EnergyPort。 */
class PowerDemandEstimatorTest {
    private static final BlockPos3 POS = new BlockPos3(1, 64, 1);
    private static final String MAP = "gt.recipe.macerator";

    private static RecipeStep recipe(int minTier, long eut) {
        RecipeStep base = new RecipeStep("r:macerate", RecipeStep.Kind.GT_MACHINE, MAP, minTier, -1,
                200, Collections.emptyList(), Collections.emptyList(), false, ItemKey.of("test:output"), 0,
                Collections.emptyList());
        return eut < 0 ? base : base.withEut(eut);
    }

    private static WorldStation machine(int tier) {
        return WorldStation.gtMachine(POS, MAP, "Macerator", tier, 500, -1);
    }

    @Test
    void knownRecipeEutUsesOverclockingInsteadOfTheTierWorstCase() {
        // tier 1 LV machine running an LV recipe: no overclock → 8 EU/t, 1A at 32V (the old worst case said 32 EU/t)
        List<PowerDemand> lv = PowerDemandEstimator.estimate(machine(1), recipe(1, 8));
        assertEquals(1, lv.size());
        PowerDemand d = lv.get(0);
        assertEquals(1, d.tier);
        assertEquals(32, d.effectiveVoltage());
        assertEquals(8L, d.euPerTick);
        assertEquals(1, d.amps);
        assertFalse(d.estimated);
        assertEquals("recipe:r:macerate", d.demandSource);
        assertEquals(POS, d.sinkPos);

        // 8 EU/t at LV recipe tier: tier 2 → 1 OC → 32 EU/t; tier 3 → 2 OC → 128 EU/t; tier 4 → 3 OC → 512 EU/t
        assertEquals(32L, PowerDemandEstimator.estimateEuT(machine(2), recipe(1, 8)));
        assertEquals(128L, PowerDemandEstimator.estimateEuT(machine(3), recipe(1, 8)));
        assertEquals(512L, PowerDemandEstimator.estimateEuT(machine(4), recipe(1, 8)));
    }

    @Test
    void recipeEutBiggerThanOneAmpProducesMultipleAmpsAtTierVoltage() {
        // tier 2 MV (128V), recipe 32 EU/t at LV → 1 OC → 128 EU/t → 1A; recipe 40 EU/t at LV → 160 EU/t → 2A
        PowerDemand d = PowerDemandEstimator.estimate(machine(2), recipe(1, 40)).get(0);
        assertEquals(2, d.tier);
        assertEquals(128, d.effectiveVoltage());
        assertEquals(160L, d.euPerTick);
        assertEquals(2, d.amps);
        assertEquals(2, d.requiredAmps());
    }

    @Test
    void unknownRecipeEutFallsBackToTheOldFullTierOneAmpEstimate() {
        List<PowerDemand> fallback = PowerDemandEstimator.estimate(machine(2), recipe(1, -1));
        assertEquals(1, fallback.size());
        PowerDemand d = fallback.get(0);
        assertTrue(d.estimated);
        assertEquals(128L, d.euPerTick);
        assertEquals(1, d.amps);
        assertEquals("tier-fallback", d.demandSource);
        assertEquals(128L, PowerDemandEstimator.estimateEuT(machine(2), recipe(1, -1)));
    }

    @Test
    void steamAndNonGtStationsAreNotPlanned() {
        assertTrue(PowerDemandEstimator.estimate(machine(1).withExtraTag("gt:steam_bronze"), recipe(1, 8)).isEmpty());
        assertTrue(PowerDemandEstimator.estimate(machine(1).withExtraTag("gt:steam_hp"), recipe(1, 8)).isEmpty());
        WorldStation vanilla = WorldStation.vanillaFurnace(POS);
        assertTrue(PowerDemandEstimator.estimate(vanilla, recipe(1, 8)).isEmpty());
        assertTrue(PowerDemandEstimator.estimate(null, recipe(1, 8)).isEmpty());
        assertEquals(0L, PowerDemandEstimator.estimateEuT(null, recipe(1, 8)));
        assertFalse(PowerDemandEstimator.isElectricStation(null));
        assertTrue(PowerDemandEstimator.isElectricStation(machine(1)));
    }

    @Test
    void steamMultiblockIsFilteredOut() {
        WorldStation steam = WorldStation.gtMultiblock(POS, "gt.recipe.steammacerator", "Steam Macerator", 1,
                31041, 0, false, Collections.<String>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList());
        assertTrue(PowerDemandEstimator.estimate(steam, recipe(1, 8)).isEmpty());
    }

    @Test
    void multiblockUsesPerHatchEnergyPortsAndTheirAcceptFaces() {
        BlockPos3 h1 = new BlockPos3(0, 64, 0);
        BlockPos3 h2 = new BlockPos3(1, 64, 0);
        int faces1 = 1 << PowerDirs.NORTH;
        int faces2 = 1 << PowerDirs.SOUTH;
        List<EnergyPort> ports = Arrays.asList(EnergyPort.input(h1, 32, 2, faces1),
                EnergyPort.input(h2, 32, 2, faces2));
        WorldStation multi = WorldStation.gtMultiblock(POS, "gt.recipe.blastfurnace", "EBF", 2, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), ports);
        List<PowerDemand> demands = PowerDemandEstimator.estimate(multi, recipe(2, 120));
        assertEquals(2, demands.size());
        assertEquals(h1, demands.get(0).sinkPos);
        assertEquals(64L, demands.get(0).euPerTick);
        assertEquals(2, demands.get(0).amps);
        assertEquals(32, demands.get(0).effectiveVoltage());
        assertTrue(demands.get(0).estimated);
        assertEquals(faces1, demands.get(0).acceptSides, "hatch accept face must reach the demand");
        assertEquals(faces2, demands.get(1).acceptSides);
        assertEquals(128L, PowerDemandEstimator.estimateEuT(multi, recipe(2, 120)));

        // no energy port data: fall back to the old whole-machine tier estimate.
        WorldStation noPorts = WorldStation.gtMultiblock(POS, "gt.recipe.blastfurnace", "EBF", 2, 1000, 0,
                false, Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList());
        List<PowerDemand> fb = PowerDemandEstimator.estimate(noPorts, recipe(2, 120));
        assertEquals(1, fb.size());
        assertEquals(POS, fb.get(0).sinkPos);
        assertEquals(128L, fb.get(0).euPerTick);
        assertTrue(fb.get(0).estimated);
    }

    @Test
    void explicitLabelOverridesStationDisplayName() {
        PowerDemand d = PowerDemandEstimator.estimate(machine(1), recipe(1, 8), "custom").get(0);
        assertEquals("custom", d.label);
    }
}
