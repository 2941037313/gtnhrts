package com.gtnhrts.rts.automation.recipe.gt;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GtCircuitFluidTest {
    @Test
    void circuitInputBecomesZeroCountCircuitIngredientAndSetsRequiredCircuit() {
        ItemKey c1 = GtRecipeReadTest.Fixtures.item("test:circuit", 1);
        ItemKey ore = GtRecipeReadTest.Fixtures.item("test:ore");
        ItemKey dust = GtRecipeReadTest.Fixtures.item("test:dust");
        GtRawRecipe raw = GtRecipeReadTest.Fixtures.full("m#0",
                List.of(GtRecipeReadTest.Fixtures.stack(c1, 1), GtRecipeReadTest.Fixtures.stack(ore, 1)),
                List.of(0, 0), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(dust, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 128L, 40, true, false, false, false);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(3L,
                List.of(new GtMapScan("gt.recipe.macerator", List.of(raw))), List.of(),
                GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "circuit");
        Recipe recipe = result.catalog().recipes().get(0);
        assertEquals(1, recipe.conditions().requiredCircuit());
        assertEquals(2, recipe.inputs().size());
        Ingredient circuit = recipe.inputs().get(0);
        assertEquals(IngredientUse.CIRCUIT, circuit.use());
        assertEquals(0, circuit.count());
        assertEquals(0, circuit.consumeChanceBp());
        assertEquals(0, circuit.batchQuantum());
        assertEquals(0, circuit.toolUsesPerBatch());
        assertEquals(List.of(c1), circuit.anyOfItems());
        assertTrue(circuit.anyOfFluids().isEmpty());
        Ingredient normal = recipe.inputs().get(1);
        assertEquals(IngredientUse.CONSUME, normal.use());
        assertEquals(List.of(ore), normal.anyOfItems());
        assertEquals(2, recipe.conditions().minTier());
        GtRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals(1, layout.circuitConfig());
        assertEquals(List.of(c1, ore), layout.itemInputs());
    }

    @Test
    void multipleDifferentCircuitsAndOutOfRangeConfigsAreRejected() {
        ItemKey c1 = GtRecipeReadTest.Fixtures.item("test:circuit", 1);
        ItemKey c2 = GtRecipeReadTest.Fixtures.item("test:circuit", 2);
        ItemKey c3 = GtRecipeReadTest.Fixtures.item("test:circuit", 3);
        ItemKey out = GtRecipeReadTest.Fixtures.item("test:out");
        GtRawRecipe two = GtRecipeReadTest.Fixtures.raw("two",
                List.of(GtRecipeReadTest.Fixtures.stack(c1, 1), GtRecipeReadTest.Fixtures.stack(c2, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(out, 1)), 32L, 10);
        GtRecipeSnapshot snapMultiple = new GtRecipeSnapshot(1L,
                List.of(new GtMapScan("gt.recipe.macerator", List.of(two))), List.of(),
                GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult multiple = GtRecipeReadTest.Fixtures.read(snapMultiple, "multiple");
        assertTrue(multiple.catalog().recipes().isEmpty());
        GtScanIssue issue = multiple.issues().get(0);
        assertEquals(PlanSeverity.WARN, issue.severity());
        assertEquals("rts.automation.recipe.gt.diag.multiple_circuits", issue.messageKey());
        assertEquals("two", issue.args().get("sample"));
        assertEquals("macerator", issue.args().get("mapKey"));
        assertEquals("RTS-PLAN-002", multiple.catalog().diagnostics().get(0).code());
        assertEquals("macerator", multiple.catalog().diagnostics().get(0).nodeKey());
        GtRawRecipe high = GtRecipeReadTest.Fixtures.raw("high",
                List.of(GtRecipeReadTest.Fixtures.stack(c3, 1)), List.of(GtRecipeReadTest.Fixtures.stack(out, 1)),
                32L, 10);
        GtReadContext ctx = GtRecipeReadTest.Fixtures.ctx("unknown-circuit",
                new GtReadLimits(256, 2000, 20000, 64, 2, 16));
        GtRecipeSnapshot snapHigh = new GtRecipeSnapshot(1L,
                List.of(new GtMapScan("gt.recipe.macerator", List.of(high))), List.of(),
                GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult unknown = new GtRecipeReader(c -> snapHigh).readAll(ctx);
        assertTrue(unknown.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.unknown_circuit", unknown.issues().get(0).messageKey());
        assertEquals(planMessage(unknown, "unknown_circuit"), "rts.automation.recipe.gt.diag.unknown_circuit");
    }

    private static String planMessage(GtRecipeReadResult result, String reason) {
        return result.catalog().diagnostics().stream().filter(d -> d.messageKey().endsWith(reason))
                .map(d -> d.messageKey()).findFirst().orElseThrow();
    }

    @Test
    void unavailableCircuitTableFailClosedAsExplicitUnavailableSource() {
        ItemKey ore = GtRecipeReadTest.Fixtures.item("test:ore");
        ItemKey out = GtRecipeReadTest.Fixtures.item("test:out");
        GtRawRecipe raw = GtRecipeReadTest.Fixtures.raw("x",
                List.of(GtRecipeReadTest.Fixtures.stack(ore, 1)), List.of(GtRecipeReadTest.Fixtures.stack(out, 1)),
                32L, 10);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(2L,
                List.of(new GtMapScan("gt.recipe.macerator", List.of(raw))), List.of(),
                GtCircuitTable.unavailable());
        GtRecipeReader reader = new GtRecipeReader(c -> snapshot);
        GtReadContext ctx = GtRecipeReadTest.Fixtures.ctx("no-circuits");
        GtRecipeSource source = (GtRecipeSource) reader.sources(ctx).get(0);
        assertEquals("gt.recipe", source.sourceId());
        assertEquals(3L, source.revision());
        assertFalse(source.available());
        RecipeCatalog fromSource = source.read();
        assertTrue(fromSource.recipes().isEmpty());
        assertEquals(1, fromSource.diagnostics().size());
        assertEquals("rts.automation.recipe.gt.diag.circuit_table_unavailable",
                fromSource.diagnostics().get(0).messageKey());
        assertEquals(PlanSeverity.ERROR, fromSource.diagnostics().get(0).severity());
        assertTrue(reader.readAll(ctx).catalog().recipes().isEmpty());
        assertTrue(reader.readMap("macerator", ctx).catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.circuit_table_unavailable",
                reader.readAll(ctx).issues().get(0).messageKey());
    }

    @Test
    void fluidInputsMergeAlternativesByCanonicalAndFluidOutputsUseMillibucketsAndChances() {
        FluidKey water = GtRecipeReadTest.Fixtures.fluid("minecraft:water");
        FluidKey lava = GtRecipeReadTest.Fixtures.fluid("minecraft:lava");
        FluidKey oil = GtRecipeReadTest.Fixtures.fluid("test:oil");
        GtRawRecipe raw = GtRecipeReadTest.Fixtures.full("f#0",
                List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.fstack(water, 500)),
                List.of(List.of(GtRecipeReadTest.Fixtures.fstack(lava, 500),
                        GtRecipeReadTest.Fixtures.fstack(water, 500))),
                List.of(2500),
                List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.fstack(oil, 1000),
                        GtRecipeReadTest.Fixtures.fstack(lava, 200)),
                List.of(0, 5000),
                List.of(), 0L, 512L, 80, true, false, false, false);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(4L,
                List.of(new GtMapScan("gt.recipe.electrolyzer", List.of(raw))), List.of(),
                GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "fluids");
        Recipe recipe = result.catalog().recipes().get(0);
        assertEquals(IngredientUse.CONSUME, recipe.inputs().get(0).use());
        assertEquals(List.of(lava, water), recipe.inputs().get(0).anyOfFluids());
        assertTrue(recipe.inputs().get(0).anyOfItems().isEmpty());
        assertEquals(500, recipe.inputs().get(0).count());
        assertEquals(2500, recipe.inputs().get(0).consumeChanceBp());
        assertEquals(0, recipe.inputs().get(0).batchQuantum());
        assertEquals(2, recipe.outputs().size());
        OutputSpec first = recipe.outputs().get(0);
        assertNull(first.item());
        assertEquals(oil, first.fluid());
        assertEquals(1000, first.count());
        assertEquals(10_000, first.chanceBp());
        assertEquals(OutputRole.PRIMARY, first.role());
        OutputSpec second = recipe.outputs().get(1);
        assertEquals(lava, second.fluid());
        assertEquals(200, second.count());
        assertEquals(5000, second.chanceBp());
        assertEquals(OutputRole.EXTRA, second.role());
        assertEquals(3, recipe.conditions().minTier());
        assertEquals(80, recipe.durationTicks());
        GtRecipeLayout layout = result.layouts().layoutOf(recipe.id()).orElseThrow();
        assertEquals(List.of(water), layout.fluidInputs());
        assertTrue(layout.outputs().isEmpty());
        assertTrue(layout.itemInputs().isEmpty());
    }

    @Test
    void chanceArrayMismatchForItemsFluidsAndOutputsSkipsRecipeWithDiagnostics() {
        ItemKey in = GtRecipeReadTest.Fixtures.item("test:in");
        ItemKey out = GtRecipeReadTest.Fixtures.item("test:out");
        FluidKey water = GtRecipeReadTest.Fixtures.fluid("minecraft:water");
        GtRawRecipe itemMismatch = GtRecipeReadTest.Fixtures.full("i",
                List.of(GtRecipeReadTest.Fixtures.stack(in, 1), GtRecipeReadTest.Fixtures.stack(in, 1)),
                List.of(0), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(out, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 32L, 10, true, false, false, false);
        GtRawRecipe fluidMismatch = GtRecipeReadTest.Fixtures.full("f",
                List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.fstack(water, 100)),
                List.of(), List.of(0, 100),
                List.of(GtRecipeReadTest.Fixtures.stack(out, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 32L, 10, true, false, false, false);
        GtRawRecipe outputMismatch = GtRecipeReadTest.Fixtures.full("o",
                List.of(GtRecipeReadTest.Fixtures.stack(in, 1)), List.of(),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(out, 1)), List.of(0, 100),
                List.of(), List.of(), List.of(), 0L, 32L, 10, true, false, false, false);
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(5L, List.of(
                new GtMapScan("gt.recipe.macerator", List.of(itemMismatch)),
                new GtMapScan("gt.recipe.electrolyzer", List.of(fluidMismatch)),
                new GtMapScan("gt.recipe.assembler", List.of(outputMismatch))),
                List.of(), GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "mismatch");
        assertTrue(result.catalog().recipes().isEmpty());
        assertEquals(3, result.issues().size());
        assertTrue(result.catalog().diagnostics().stream().allMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.gt.diag.chance_mismatch")
                && d.args().get("count").equals(1)));
        assertTrue(result.issues().stream().allMatch(i -> i.messageKey().endsWith(".chance_mismatch")));
    }
}
