package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class Ic2ReadTest {
    @Test
    void ic2BasicMachinesMapAlternativesCountsProbabilitiesDurationAndMachineGroup() {
        ItemKey dust = VanillaCraftingReadTest.Fixtures.item("test:dust");
        ItemKey ingot = VanillaCraftingReadTest.Fixtures.item("test:ingot");
        ItemKey byprod = VanillaCraftingReadTest.Fixtures.item("test:byproduct");
        ItemKey oreA = VanillaCraftingReadTest.Fixtures.item("test:ore_a");
        ItemKey oreB = VanillaCraftingReadTest.Fixtures.item("test:ore_b");
        RawIc2Entry macerator = new RawIc2Entry("macerator", List.of(oreB, oreA, oreB), 2,
                List.of(new RawIc2Output(byprod, 1, 500), new RawIc2Output(dust, 2, 10_000),
                        new RawIc2Output(ingot, 1, 100)), 77);
        RawIc2Entry compressor = new RawIc2Entry("compressor", List.of(ingot), 1,
                List.of(new RawIc2Output(dust, 1, 3000), new RawIc2Output(byprod, 1, 2000)), 55);
        RawIc2Entry unknown = new RawIc2Entry("blast_furnace", List.of(ingot), 1,
                List.of(new RawIc2Output(dust, 1, 10_000)), 40);
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(4L, List.of(), List.of(), List.of(),
                List.of(), List.of(macerator, compressor, unknown), List.of());
        VanillaRecipeReadResult result = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("ic2"));
        assertEquals(2, result.catalog().recipes().size());
        Recipe mac = result.catalog().recipes().stream()
                .filter(r -> r.machineGroup().equals("ic2.macerator")).findFirst().orElseThrow();
        assertEquals("ic2", mac.sourceId());
        assertEquals(RecipeKind.MACHINE, mac.kind());
        assertEquals(Set.of("ic2.macerator"), mac.conditions().allowedMachineIds());
        assertEquals(1, mac.conditions().minTier());
        assertNull(mac.fuel());
        assertEquals(77, mac.durationTicks());
        assertTrue(mac.id().canonical().matches("ic2:macerator/[0-9a-f]{16}"));
        Ingredient input = mac.inputs().get(0);
        assertEquals(List.of(oreA, oreB), input.anyOfItems());
        assertEquals(2, input.count());
        assertEquals(IngredientUse.CONSUME, input.use());
        assertEquals(10_000, input.consumeChanceBp());
        assertEquals(0, input.batchQuantum());
        assertEquals(0, input.toolUsesPerBatch());
        assertEquals(3, mac.outputs().size());
        assertEquals(OutputRole.EXTRA, mac.outputs().get(0).role());
        assertEquals(500, mac.outputs().get(0).chanceBp());
        assertEquals(OutputRole.PRIMARY, mac.outputs().get(1).role());
        assertEquals(10_000, mac.outputs().get(1).chanceBp());
        assertEquals(OutputRole.EXTRA, mac.outputs().get(2).role());
        Recipe comp = result.catalog().recipes().stream()
                .filter(r -> r.machineGroup().equals("ic2.compressor")).findFirst().orElseThrow();
        assertEquals(OutputRole.PRIMARY, comp.outputs().get(0).role());
        assertEquals(3000, comp.outputs().get(0).chanceBp());
        assertEquals(OutputRole.EXTRA, comp.outputs().get(1).role());
        assertEquals(2000, comp.outputs().get(1).chanceBp());
        assertEquals(55, comp.durationTicks());
        assertTrue(result.layouts().all().isEmpty());
        assertTrue(result.catalog().diagnostics().stream().anyMatch(d -> d.messageKey().equals(
                "rts.automation.recipe.vanilla.diag.provider_unavailable")
                && d.severity().name().equals("INFO")
                && "blast_furnace".equals(d.args().get("sample"))
                && "ic2".equals(d.nodeKey())));
    }

    @Test
    void missingDurationEmptyOutputUnreadableInputAndUnknownMachineAreIsolated() {
        ItemKey input = VanillaCraftingReadTest.Fixtures.item("test:input");
        ItemKey output = VanillaCraftingReadTest.Fixtures.item("test:output");
        List<RawIc2Entry> entries = List.of(
                new RawIc2Entry("macerator", List.of(input), 1, List.of(new RawIc2Output(output, 1, 10_000)), 0),
                new RawIc2Entry("compressor", List.of(input), 1, List.of(), 20),
                new RawIc2Entry("extractor", List.of(), 1, List.of(new RawIc2Output(output, 1, 10_000)), 20),
                new RawIc2Entry("ore_washer", List.of(input), 0, List.of(new RawIc2Output(output, 1, 10_000)), 20),
                new RawIc2Entry("centrifuge", List.of(input), 1, List.of(new RawIc2Output(output, 1, 10_000)), -5));
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(8L, List.of(), List.of(), List.of(),
                List.of(), entries, List.of());
        RecipeCatalog catalog = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("ic2-bad")).catalog();
        assertTrue(catalog.recipes().isEmpty());
        var missing = catalog.diagnostics().stream()
                .filter(d -> d.messageKey().endsWith(".missing_duration")).findFirst().orElseThrow();
        assertEquals(2, missing.args().get("count"));
        assertEquals("centrifuge,macerator", missing.args().get("sample"));
        var empty = catalog.diagnostics().stream()
                .filter(d -> d.messageKey().endsWith(".empty_output")).findFirst().orElseThrow();
        assertEquals(1, empty.args().get("count"));
        assertEquals("compressor", empty.args().get("sample"));
        var unreadable = catalog.diagnostics().stream()
                .filter(d -> d.messageKey().endsWith(".unreadable_input")).findFirst().orElseThrow();
        assertEquals(2, unreadable.args().get("count"));
        assertEquals("extractor,ore_washer", unreadable.args().get("sample"));
        assertTrue(catalog.diagnostics().stream().allMatch(d -> d.code().equals("RTS-PLAN-002")
                && d.nodeKey().equals("ic2") && d.stageIndex() == -1));
    }
}
