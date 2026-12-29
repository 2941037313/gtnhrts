package com.gtnhrts.building.power;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S4 蒸汽管道规格与选管：GT MTEFluidPipe 的 mCapacity/mPipeAmount/mHeatResistance/mGasProof 口径，
 * 只有单通道 + 气密 + 耐热 ≥ 蒸汽温度 + 吞吐量够的管道可用于蒸汽。
 */
class SteamPipeCatalogTest {
    /** 与 GT5U 5.09.54.265 LoaderMetaPipeEntities 实测数据一致（id/材料/尺寸/吞吐/耐热/通道/气密）。 */
    static final SteamPipeSpec COPPER_SMALL = new SteamPipeSpec("pipeSmallCopper", "Copper", "small",
            6, 1696, 1, true, "injected");
    static final SteamPipeSpec COPPER_MEDIUM = new SteamPipeSpec("pipeMediumCopper", "Copper", "medium",
            20, 1696, 1, true, "injected");
    static final SteamPipeSpec BRONZE_SMALL = new SteamPipeSpec("pipeSmallBronze", "Bronze", "small",
            40, 2000, 1, true, "injected");
    static final SteamPipeSpec BRONZE_MEDIUM = new SteamPipeSpec("pipeMediumBronze", "Bronze", "medium",
            120, 2000, 1, true, "injected");
    static final SteamPipeSpec BRONZE_LARGE = new SteamPipeSpec("pipeLargeBronze", "Bronze", "large",
            240, 2000, 1, true, "injected");
    static final SteamPipeSpec STEEL_MEDIUM = new SteamPipeSpec("pipeMediumSteel", "Steel", "medium",
            240, 2500, 1, true, "injected");
    static final SteamPipeSpec WOOD_MEDIUM = new SteamPipeSpec("pipeMediumWood", "Wood", "medium",
            30, 350, 1, false, "injected");
    static final SteamPipeSpec BRONZE_QUAD = new SteamPipeSpec("pipeQuadrupleBronze", "Bronze", "quadruple",
            120, 2000, 4, true, "injected");

    private static SteamPipeCatalog catalog(SteamPipeSpec... specs) {
        return SteamPipeCatalog.of(Arrays.asList(specs));
    }

    @Test
    void steamNeedsSingleChannelGasTightAndHeatResistantPipes() {
        assertTrue(COPPER_SMALL.adequateFor(6, 400));
        assertFalse(COPPER_SMALL.adequateFor(7, 400), "throughput must be >= demand");
        assertFalse(WOOD_MEDIUM.adequateFor(10, 400), "350K heat resistance and not gas proof");
        assertFalse(WOOD_MEDIUM.adequateFor(10, 300), "wood is not gas proof even below its heat limit");
        assertFalse(BRONZE_MEDIUM.adequateFor(0, 2001), "heat limit exceeded");
        assertTrue(BRONZE_MEDIUM.adequateFor(0, 2000), "heat limit is inclusive");
        assertFalse(BRONZE_QUAD.adequateFor(1, 400), "multi-fluid pipes need channel colour config → not auto-planned");
        assertEquals(120, BRONZE_MEDIUM.throughputLt);
    }

    @Test
    void selectsTheSmallestAdequatePipe() {
        SteamPipeCatalog cat = catalog(COPPER_SMALL, COPPER_MEDIUM, BRONZE_SMALL, BRONZE_MEDIUM, BRONZE_LARGE,
                STEEL_MEDIUM, WOOD_MEDIUM, BRONZE_QUAD);
        assertEquals("pipeSmallCopper", cat.select(6, 400).id);
        assertEquals("pipeMediumCopper", cat.select(7, 400).id);
        assertEquals("pipeSmallBronze", cat.select(21, 400).id);
        assertEquals("pipeMediumBronze", cat.select(41, 400).id);
        assertEquals("pipeMediumBronze", cat.select(120, 400).id);
        assertEquals("pipeLargeBronze", cat.select(121, 400).id, "bronze large 240 ties with steel medium → id order");
        assertNull(cat.select(241, 400), "nothing carries >240 L/t here");
        assertTrue(cat.selectable(400, 400).isEmpty());
        for (SteamPipeSpec s : cat.selectable(30, 400)) {
            assertTrue(s.gasProof, "gas proof required: " + s);
            assertEquals(1, s.channels, "single channel only: " + s);
            assertTrue(s.heatResistance >= 400);
            assertTrue(s.throughputLt >= 30);
        }
    }

    @Test
    void temperatureFiltersOutPipesThatWouldBurn() {
        SteamPipeCatalog cat = catalog(COPPER_SMALL, BRONZE_MEDIUM, WOOD_MEDIUM);
        assertEquals("pipeSmallCopper", cat.select(5, 400).id);
        assertEquals("pipeMediumBronze", cat.select(5, 1700).id, "copper 1696K can not carry 1700K steam");
        for (SteamPipeSpec s : cat.selectable(5, 1700)) {
            assertFalse("pipeSmallCopper".equals(s.id), "copper must be filtered out above 1696K");
            assertTrue(s.heatResistance >= 1700);
        }
        assertTrue(cat.selectable(5, 2001).isEmpty(), "no pipe withstands 2001K");
    }

    @Test
    void stockPreferenceOnlyBreaksThroughputTies() {
        SteamPipeCatalog empty = catalog(COPPER_SMALL, BRONZE_SMALL, BRONZE_MEDIUM)
                .withStock(Collections.<String, Integer>emptyMap());
        // Empty stock map = unknown stock → all selectable, smallest throughput still wins.
        assertEquals("pipeSmallCopper", empty.select(5, 400).id);

        SteamPipeCatalog withStock = catalog(BRONZE_LARGE, STEEL_MEDIUM)
                .withStock(Collections.singletonMap("pipeLargeBronze", 0));
        // large bronze and medium steel are both 240 L/t; bronze is out of stock → steel is preferred.
        assertEquals("pipeMediumSteel", withStock.select(200, 400).id);
        assertTrue(withStock.stockOf("pipeLargeBronze") == 0);
        assertEquals(-1, withStock.stockOf("missing"));
        assertTrue(withStock.selectable(200, 400).get(0).id.equals("pipeMediumSteel"));
        List<SteamPipeSpec> list = catalog(BRONZE_LARGE, STEEL_MEDIUM).selectable(200, 400);
        assertEquals("pipeLargeBronze", list.get(0).id, "unknown stock is treated as usable; ties use id order");
    }

    @Test
    void emptyOrNullCatalogNeverThrowsAndSelectsNothing() {
        assertTrue(SteamPipeCatalog.empty().isEmpty());
        assertNull(SteamPipeCatalog.empty().select(1, 400));
        assertTrue(SteamPipeCatalog.of(null).isEmpty());
        assertTrue(SteamPipeCatalog.of(Collections.<SteamPipeSpec>emptyList()).isEmpty());
        assertTrue(catalog(BRONZE_MEDIUM).specs().size() == 1);
        assertEquals(120, catalog(BRONZE_MEDIUM).specs().get(0).throughputLt);
    }

    @Test
    void throughputDerivationMatchesTheLoaderBytecode() {
        // Builder: tiny=base/6, small=base/3, medium=base, large=base×2, huge=base×4;
        // getCapacity()=mCapacity×20×mPipeAmount L/s → per-tick per-channel = mCapacity.
        assertEquals(120, SteamMath.pipeThroughputLt(120, 1));
        assertEquals(40, SteamMath.pipeThroughputLt(120 / 3, 1));
        assertEquals(240, SteamMath.pipeThroughputLt(120 * 2, 1));
        assertEquals(480, SteamMath.pipeThroughputLt(120 * 4, 1));
        assertEquals(6, SteamMath.pipeThroughputLt(20 / 3, 1));
        assertEquals(2400, SteamMath.pipeThroughputLt(600 * 4, 1), "huge tungstensteel = 2400 L/t");
        assertEquals(480, SteamMath.pipeThroughputLt(120, 4), "quadruple bronze = 4×120 L/t across channels");
        assertEquals(Integer.MAX_VALUE, SteamMath.pipeThroughputLt(Integer.MAX_VALUE, 4));
        assertEquals(0, SteamMath.pipeThroughputLt(0, 1));
    }

    @Test
    void oreDictionaryReaderIsSafeInHeadlessTests() {
        // GT/OreDict are absent from the plain JUnit classpath → must return an empty table, not throw.
        SteamPipeCatalog cat = SteamPipeCatalog.fromOreDictionary();
        assertNotNull(cat);
        assertTrue(cat.isEmpty());
        assertNull(cat.select(1, 400));
    }

    @Test
    void injectedSpecsAreNormalised() {
        SteamPipeSpec s = new SteamPipeSpec("x", " Bronze ", "medium", -5, -1, 0, true, null);
        assertEquals(0, s.throughputLt);
        assertEquals(0, s.heatResistance);
        assertEquals(1, s.channels);
        assertEquals("", s.source);
        assertEquals("medium", s.size);
        assertTrue(s.adequateFor(0, 0), "zero-throughput spec is 'adequate' only for zero demand at 0K");
        assertFalse(s.adequateFor(1, 0));
        assertEquals(120, new SteamPipeSpec("y", 120, 2000, true).throughputLt);
    }
}
