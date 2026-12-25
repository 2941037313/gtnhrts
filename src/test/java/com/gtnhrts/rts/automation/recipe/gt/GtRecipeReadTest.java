package com.gtnhrts.rts.automation.recipe.gt;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits;
import java.util.*;
import org.junit.jupiter.api.Test;

public final class GtRecipeReadTest {
    public static final class Fixtures {
        public static ItemKey item(String id) { return new ItemKey(id, 0, ""); }
        public static ItemKey item(String id, int meta) { return new ItemKey(id, meta, ""); }
        public static FluidKey fluid(String name) { return new FluidKey(name, ""); }
        public static GtRawItemStack stack(ItemKey key, int size) { return new GtRawItemStack(key, size); }
        public static GtRawFluidStack fstack(FluidKey key, int mb) { return new GtRawFluidStack(key, mb); }
        public static GtReadContext ctx(String id) {
            return new GtReadContext(id, 3L, 99L, RecipeModelLimits.standard(), GtReadLimits.standard());
        }
        public static GtReadContext ctx(String id, GtReadLimits limits) {
            return new GtReadContext(id, 3L, 99L, RecipeModelLimits.standard(), limits);
        }
        public static GtCircuitTable circuits() {
            Map<ItemKey, Integer> map = new LinkedHashMap<>();
            map.put(item("test:circuit", 1), 1);
            map.put(item("test:circuit", 2), 2);
            map.put(item("test:circuit", 3), 3);
            return new GtCircuitTable(map);
        }
        public static GtRawRecipe raw(String key, List<GtRawItemStack> in, List<GtRawItemStack> out,
                long euT, int duration) {
            return new GtRawRecipe(key, in, List.of(), List.of(), List.of(), List.of(),
                    out, List.of(), List.of(), List.of(), List.of(), 0L, euT, duration,
                    true, false, false, false);
        }
        public static GtRawRecipe full(String key, List<GtRawItemStack> in, List<Integer> inChances,
                List<GtRawFluidStack> fluids, List<List<GtRawFluidStack>> altFluids, List<Integer> fluidChances,
                List<GtRawItemStack> out, List<Integer> outChances,
                List<GtRawFluidStack> fluidOut, List<Integer> fluidOutChances,
                List<GtRawSpecialSlot> specials, long specialValue, long euT, int duration,
                boolean enabled, boolean hidden, boolean fake, boolean nbtSensitive) {
            return new GtRawRecipe(key, in, inChances, fluids, altFluids, fluidChances,
                    out, outChances, fluidOut, fluidOutChances, specials, specialValue, euT, duration,
                    enabled, hidden, fake, nbtSensitive);
        }
        public static GtRecipeReadResult read(GtRecipeSnapshot snapshot, String id) {
            return new GtRecipeReader(c -> snapshot).readAll(ctx(id));
        }
    }

    @Test
    void ordinarySingleBlockMapPreservesInputOrderMapsVoltageDurationAndLayout() {
        ItemKey ore = Fixtures.item("test:ore");
        ItemKey dust = Fixtures.item("test:dust");
        ItemKey byproduct = Fixtures.item("test:byproduct");
        GtRawRecipe raw = Fixtures.raw("macerator#0",
                List.of(Fixtures.stack(ore, 2)), List.of(Fixtures.stack(dust, 2), Fixtures.stack(byproduct, 1)),
                32L, 100);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(10L,
                List.of(new GtMapScan("gt.recipe.macerator", List.of(raw))), List.of(), Fixtures.circuits());
        GtRecipeReadResult result = new GtRecipeReader(c -> snapshot).readAll(Fixtures.ctx("gt-read"));
        assertEquals(1, result.catalog().recipes().size());
        Recipe recipe = result.catalog().recipes().get(0);
        assertTrue(recipe.id().canonical().matches("gt:macerator/[0-9a-f]{16}"));
        assertEquals("gt.recipe", recipe.sourceId());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertEquals("gt.macerator", recipe.machineGroup());
        assertEquals(100, recipe.durationTicks());
        assertTrue(recipe.flags().isEmpty());
        assertNull(recipe.fuel());
        assertEquals(Set.of("gt.macerator"), recipe.conditions().allowedMachineIds());
        assertEquals(1, recipe.conditions().minTier());
        assertEquals(0, recipe.conditions().requiredHeatK());
        assertEquals(-1, recipe.conditions().requiredCircuit());
        assertFalse(recipe.conditions().cleanroom());
        assertFalse(recipe.conditions().requireFormedStructure());
        assertFalse(recipe.conditions().requireMaintenance());
        Ingredient input = recipe.inputs().get(0);
        assertEquals(List.of(ore), input.anyOfItems());
        assertEquals(2, input.count());
        assertEquals(IngredientUse.CONSUME, input.use());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(0, input.batchQuantum());
        assertEquals(0, input.toolUsesPerBatch());
        assertEquals(2, recipe.outputs().size());
        assertEquals(OutputRole.PRIMARY, recipe.outputs().get(0).role());
        assertEquals(10_000, recipe.outputs().get(0).chanceBp());
        assertEquals(2, recipe.outputs().get(0).count());
        assertEquals(OutputRole.EXTRA, recipe.outputs().get(1).role());
        assertEquals(1, recipe.outputs().get(1).count());
        assertEquals(List.of("gt.macerator"), result.groups());
        assertTrue(result.issues().isEmpty());
        GtRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals("macerator", layout.mapKey());
        assertEquals("gt.macerator", layout.machineGroup());
        assertEquals(RecipeKind.MACHINE, layout.machineKind());
        assertEquals(List.of(ore), layout.itemInputs());
        assertTrue(layout.fluidInputs().isEmpty());
        assertEquals(0, layout.circuitConfig());
        assertEquals(GtSpecialSlotRule.NONE, layout.specialSlot());
        assertTrue(layout.controllerSlot().isEmpty());
        assertEquals(List.of(dust, byproduct), layout.outputs());
        assertEquals(32L, layout.euT());
        assertEquals(100, layout.durationTicks());
        assertEquals(List.of(layout), result.layouts().all());
        GtReadContext ctx = Fixtures.ctx("gt-read");
        GtRecipeReader reader = new GtRecipeReader(c -> snapshot);
        assertEquals(result, reader.readAll(ctx));
        assertEquals(result, reader.readAll(ctx));
        assertEquals(0, result.catalog().diagnostics().size());
        assertEquals(RecipeKind.MACHINE, GtMachineGroupTable.find("macerator").orElseThrow().kind());
        assertEquals(0, GtMachineGroupTable.find("macerator").orElseThrow().minTier());
        assertTrue(reader.readMap("macerator", ctx).catalog().recipes().size() == 1);
        assertTrue(reader.readMap("absent_map", ctx).catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.map_unsupported",
                reader.readMap("absent_map", ctx).catalog().diagnostics().get(0).messageKey());
    }

    @Test
    void normalizedMapKeysMapPrefixesAndMultipleGroupsAreSortedByMapKey() {
        assertEquals("macerator", GtRecipeMapper.mapKeyOf("gt.recipe.macerator"));
        assertEquals("bacteriavat", GtRecipeMapper.mapKeyOf("bw.recipe.BacteriaVat"));
        assertEquals("blast_furnace", GtRecipeMapper.mapKeyOf("gtnhlanth.recipe.Blast_Furnace"));
        assertEquals("custom_key", GtRecipeMapper.mapKeyOf("gt.recipe.Custom  Key"));
        assertEquals("foo_bar", GtRecipeMapper.mapKeyOf("gt.recipe.Foo---Bar"));
        assertThrows(IllegalArgumentException.class, () -> GtRecipeMapper.mapKeyOf(""));
        ItemKey in = Fixtures.item("test:in");
        ItemKey out = Fixtures.item("test:out");
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(5L, List.of(
                new GtMapScan("gt.recipe.macerator", List.of(Fixtures.raw("m#0", List.of(Fixtures.stack(in, 1)),
                        List.of(Fixtures.stack(out, 1)), 32L, 20))),
                new GtMapScan("bw.recipe.BacteriaVat", List.of(Fixtures.raw("b#0", List.of(Fixtures.stack(in, 1)),
                        List.of(Fixtures.stack(out, 1)), 128L, 40)))),
                List.of(), Fixtures.circuits());
        GtRecipeReadResult result = Fixtures.read(snapshot, "multi");
        assertEquals(2, result.catalog().recipes().size());
        assertEquals(List.of("gt.bacteriavat", "gt.macerator"), result.groups());
        assertEquals(Set.of("gt.bacteriavat", "gt.macerator"),
                result.catalog().recipes().stream().map(Recipe::machineGroup).collect(java.util.stream.Collectors.toSet()));
        assertTrue(result.catalog().diagnostics().isEmpty());
    }

    @Test
    void voltageTierTableBoundsAndChanceCodecVectorsAreExact() {
        assertEquals(OptionalInt.of(0), GtVoltageTierTable.tierFor(0L));
        assertEquals(OptionalInt.of(0), GtVoltageTierTable.tierFor(-128L));
        long[] voltages = {32L, 128L, 512L, 2048L, 8192L, 32768L, 131072L, 524288L, 2097152L};
        for (int i = 0; i < voltages.length; i++) {
            assertEquals(OptionalInt.of(i + 1), GtVoltageTierTable.tierFor(voltages[i]));
        }
        assertEquals(OptionalInt.of(1), GtVoltageTierTable.tierFor(31L));
        assertEquals(OptionalInt.of(2), GtVoltageTierTable.tierFor(33L));
        assertEquals(OptionalInt.empty(), GtVoltageTierTable.tierFor(2_097_153L));
        assertEquals(9, GtVoltageTierTable.tierVoltages().length);
        assertEquals(10_000, GtChanceCodec.decode(0));
        assertEquals(1, GtChanceCodec.decode(1));
        assertEquals(10_000, GtChanceCodec.decode(10_000));
        assertTrue(GtChanceCodec.valid(0));
        assertTrue(GtChanceCodec.valid(10_000));
        assertFalse(GtChanceCodec.valid(-1));
        assertFalse(GtChanceCodec.valid(10_001));
        assertThrows(IllegalArgumentException.class, () -> GtChanceCodec.decode(-1));
        assertThrows(IllegalArgumentException.class, () -> GtChanceCodec.decode(10_001));
    }
}
