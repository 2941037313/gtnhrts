package com.gtnhrts.building.power;

import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S4 蒸汽需求：配方固定蒸汽输入（Σ steam 流体 mB × batches ÷ durationTicks，向上取整）优先；
 * 否则回退 GtMachineInspector.estimateSteamDemandLt 同公式；非蒸汽站不出蒸汽需求（也不影响 EU 需求）。
 */
class SteamDemandTest {
    private static final BlockPos3 POS = new BlockPos3(1, 64, 1);

    private static IngredientSpec fluid(String name, int count) {
        return new IngredientSpec(Collections.singletonList(ItemKey.fluid(name)), count, false, false, 0, name);
    }

    private static IngredientSpec nonConsumedSteam(int count) {
        return new IngredientSpec(Collections.singletonList(ItemKey.fluid("steam")), count, true, false, 0, "steam");
    }

    private static RecipeStep recipe(String id, int duration, long eut, IngredientSpec... inputs) {
        RecipeStep base = new RecipeStep(id, RecipeStep.Kind.GT_MACHINE, "gt.recipe.steamfurnace", 1, -1,
                duration, Arrays.asList(inputs), Collections.emptyList(), false, ItemKey.of("test:out"), 1,
                Collections.emptyList());
        return eut < 0 ? base : base.withEut(eut);
    }

    private static WorldStation bronze(String machineId) {
        return WorldStation.gtMachine(POS, machineId, "Bronze Steam Machine", 1, 500, -1)
                .withExtraTag("gt:steam_bronze");
    }

    private static WorldStation hp(String machineId) {
        return WorldStation.gtMachine(POS, machineId, "High Pressure Steam Machine", 1, 501, -1)
                .withExtraTag("gt:steam_hp");
    }

    private static WorldStation steamMultiblock(int metaTileId, String name) {
        return WorldStation.gtMultiblock(POS, "gt.recipe.steammacerator", name, 1, metaTileId, 0, false,
                Collections.<String>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList(), Collections.<BlockPos3>emptyList(),
                Collections.<BlockPos3>emptyList());
    }

    @Test
    void fixedSteamInputBecomesLitersPerTickWithCeilingDivision() {
        WorldStation st = bronze("gt.recipe.steamfurnace");
        // 1000 mB per 200 ticks = 5 L/t
        SteamDemand d = PowerDemandEstimator.estimateSteam(st, recipe("r:steamfurnace", 200, -1,
                fluid("steam", 1000))).get(0);
        assertEquals(POS, d.sinkPos);
        assertEquals("Bronze Steam Machine", d.label);
        assertEquals(5L, d.litersPerTick);
        assertFalse(d.estimated);
        assertEquals("recipe:r:steamfurnace", d.demandSource);
        assertEquals(PowerDirs.ALL, d.acceptSides);
        assertEquals(5L, PowerDemandEstimator.estimateSteamLt(st, recipe("r:steamfurnace", 200, -1,
                fluid("steam", 1000))));

        // 1000 mB over 150 ticks = 6.66… → ceil 7 L/t
        assertEquals(7L, PowerDemandEstimator.estimateSteam(st, recipe("r:steamfurnace", 150, -1,
                fluid("steam", 1000))).get(0).litersPerTick);
        // 10 mB over 1 tick = 10 L/t
        assertEquals(10L, PowerDemandEstimator.estimateSteam(st, recipe("r:steamfurnace", 1, -1,
                fluid("steam", 10))).get(0).litersPerTick);
        // batches=3: 1000×3 / 200 = 15 L/t
        assertEquals(15L, SteamMath.fixedSteamInputLitersPerTick(recipe("r:steamfurnace", 200, -1,
                fluid("steam", 1000)), 3));
    }

    @Test
    void multipleSteamInputsAreSummedAndNonSteamOrNonConsumedEntriesIgnored() {
        RecipeStep r = recipe("r:mix", 100, -1,
                fluid("steam", 1000), fluid("steam", 500), fluid("water", 2000),
                nonConsumedSteam(777), fluid("Steam", 250));
        assertEquals(1750L, SteamMath.fixedSteamInputMb(r));
        assertEquals(18L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steammixer"), r).get(0).litersPerTick,
                "1750 mB / 100 ticks = 17.5 → ceil 18 L/t");
        assertEquals(0L, SteamMath.fixedSteamInputMb(recipe("r:dry", 100, -1, fluid("water", 1000))));
        assertEquals(-1L, SteamMath.fixedSteamInputLitersPerTick(recipe("r:dry", 100, -1,
                fluid("water", 1000)), 1));
    }

    @Test
    void fixedSteamInputWinsOverTheEuBasedFallback() {
        WorldStation st = bronze("gt.recipe.steamfurnace");
        RecipeStep r = recipe("r:steamfurnace", 200, 8, fluid("steam", 1000));
        SteamDemand d = PowerDemandEstimator.estimateSteam(st, r).get(0);
        assertEquals(5L, d.litersPerTick, "fixed input must win over the ×2 EU-based fallback (which would be 16)");
        assertFalse(d.estimated);
        assertEquals("recipe:r:steamfurnace", d.demandSource);
    }

    @Test
    void fallbackFormulaMatchesTheInspectorHeuristicsForBronzeAndHighPressure() {
        RecipeStep noSteam = recipe("r:none", 100, -1);
        // bronze: eut×2 clamped to [8,32]; without eut: furnace 8, alloy/hammer 32, other 16
        assertEquals(16L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamfurnace"),
                recipe("r:none", 100, 8)).get(0).litersPerTick);
        assertEquals(32L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamfurnace"),
                recipe("r:none", 100, 24)).get(0).litersPerTick);
        assertEquals(8L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamfurnace"), noSteam)
                .get(0).litersPerTick);
        assertEquals(32L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamalloysmelter"), noSteam)
                .get(0).litersPerTick);
        assertEquals(16L, PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamcompressor"), noSteam)
                .get(0).litersPerTick);
        SteamDemand fb = PowerDemandEstimator.estimateSteam(bronze("gt.recipe.steamfurnace"), noSteam).get(0);
        assertTrue(fb.estimated);
        assertEquals("steam-fallback", fb.demandSource);

        // high pressure: eut×4 clamped to [16,64]; without eut: alloy/hammer 64, other 32
        assertEquals(32L, PowerDemandEstimator.estimateSteam(hp("gt.recipe.steamfurnace"),
                recipe("r:none", 100, 8)).get(0).litersPerTick);
        assertEquals(64L, PowerDemandEstimator.estimateSteam(hp("gt.recipe.steamfurnace"),
                recipe("r:none", 100, 32)).get(0).litersPerTick);
        assertEquals(32L, PowerDemandEstimator.estimateSteam(hp("gt.recipe.steamfurnace"), noSteam)
                .get(0).litersPerTick);
        assertEquals(64L, PowerDemandEstimator.estimateSteam(hp("gt.recipe.steamforgehammer"), noSteam)
                .get(0).litersPerTick);
    }

    @Test
    void steamMultiblockFallbackIsClampedTo32Through128() {
        WorldStation multi = steamMultiblock(31041, "Steam Grinder");
        assertEquals(64L, PowerDemandEstimator.estimateSteam(multi, recipe("r:none", 100, -1)).get(0).litersPerTick);
        assertEquals(64L, PowerDemandEstimator.estimateSteam(multi, recipe("r:none", 100, 8)).get(0).litersPerTick,
                "8×8=64");
        assertEquals(128L, PowerDemandEstimator.estimateSteam(multi, recipe("r:none", 100, 20)).get(0).litersPerTick,
                "20×8=160 clamped to 128");
        assertEquals(32L, PowerDemandEstimator.estimateSteam(multi, recipe("r:none", 100, 1)).get(0).litersPerTick,
                "1×8=8 clamped to 32");
    }

    @Test
    void steamStationsAreRecognisedButNeverEmitElectricDemands() {
        WorldStation bronze = bronze("gt.recipe.steamfurnace");
        WorldStation hp = hp("gt.recipe.steamfurnace");
        WorldStation multi = steamMultiblock(31041, "Steam Macerator");
        assertTrue(PowerDemandEstimator.isSteamStation(bronze));
        assertTrue(PowerDemandEstimator.isSteamStation(hp));
        assertTrue(PowerDemandEstimator.isSteamStation(multi));
        assertFalse(PowerDemandEstimator.isElectricStation(bronze));
        assertFalse(PowerDemandEstimator.isElectricStation(hp));
        assertFalse(PowerDemandEstimator.isElectricStation(multi));

        RecipeStep r = recipe("r:none", 100, 8);
        assertTrue(PowerDemandEstimator.estimate(bronze, r).isEmpty(), "EU demand still excludes steam machines");
        assertTrue(PowerDemandEstimator.estimate(hp, r).isEmpty());
        assertTrue(PowerDemandEstimator.estimate(multi, r).isEmpty());
        assertEquals(0L, PowerDemandEstimator.estimateEuT(bronze, r));
        // and non-steam stations never produce steam demands
        WorldStation electric = WorldStation.gtMachine(POS, "gt.recipe.macerator", "Macerator", 1, 500, -1);
        assertFalse(PowerDemandEstimator.isSteamStation(electric));
        assertTrue(PowerDemandEstimator.estimateSteam(electric, r).isEmpty());
        assertTrue(PowerDemandEstimator.estimateSteam(null, r).isEmpty());
        assertTrue(PowerDemandEstimator.estimateSteam(WorldStation.vanillaFurnace(POS), r).isEmpty());
        assertEquals(0L, PowerDemandEstimator.estimateSteamLt(null, r));
    }

    @Test
    void steamDemandValueSemantics() {
        SteamDemand d = SteamDemand.of(POS, "x", 64L, true, "steam-fallback");
        assertEquals(64L, d.litersPerTick);
        assertTrue(d.isSteam());
        assertFalse(d.withLitersPerTick(0L).isSteam());
        SteamDemand masked = d.withAcceptSides(1 << PowerDirs.UP);
        assertEquals(1 << PowerDirs.UP, masked.acceptSides);
        assertEquals(64L, masked.litersPerTick);
        BlockPos3 other = new BlockPos3(9, 9, 9);
        SteamDemand moved = d.withSinkPos(other, 1 << PowerDirs.DOWN);
        assertEquals(other, moved.sinkPos);
        assertEquals(1 << PowerDirs.DOWN, moved.acceptSides);
        assertEquals(PowerDirs.ALL, d.acceptSides, "original must stay unchanged");
    }
}
