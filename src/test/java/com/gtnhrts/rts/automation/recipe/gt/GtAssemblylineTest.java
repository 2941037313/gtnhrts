package com.gtnhrts.rts.automation.recipe.gt;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GtAssemblylineTest {
    private static final ItemKey IN = GtRecipeReadTest.Fixtures.item("test:in");
    private static final ItemKey OUT = GtRecipeReadTest.Fixtures.item("test:out");

    private static GtRawRecipe raw(String key, boolean fake) {
        return new GtRawRecipe(key,
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(),
                List.of(), List.of(), List.of(), 0L, 32L, 20, true, false, fake, false);
    }

    private static GtMapScan map(String registeredName, String rawKey, boolean fake) {
        return new GtMapScan(registeredName, List.of(raw(rawKey, fake)));
    }

    @Test
    void skippedAndExcludedP053MapsProduceNoRecipesAndNoDiagnostics() {
        List<GtMapScan> maps = List.of(
                map("gt.recipe.scanner", "scanner", false),
                map("gt.recipe.replicator", "replicator", false),
                map("gt.recipe.massfab", "massfab", false),
                map("gt.recipe.uuamplifier", "uuamplifier", false),
                map("gt.recipe.researchStation", "researchstation", false),
                map("gt.recipe.fakeAssemblylineProcess", "fake-al", false),
                map("gt.recipe.fakecuttingsaw", "fake-saw", false),
                map("gt.recipe.cokeoven", "cokeoven", false),
                map("gt.recipe.industrialcokeoven", "industrialcokeoven", false),
                map("gt.recipe.cauldron", "cauldron", false),
                map("gt.recipe.industrialChisel", "industrialchisel", false));
        GtRecipeSnapshot snapshot = new GtRecipeSnapshot(3L, maps, List.of(), GtRecipeReadTest.Fixtures.circuits());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "policy-skip");
        assertTrue(result.catalog().recipes().isEmpty());
        assertTrue(result.catalog().diagnostics().isEmpty());
        assertTrue(result.issues().isEmpty());
        assertTrue(result.groups().isEmpty());
        assertTrue(result.layouts().all().isEmpty());
        assertEquals(GtMapPolicy.Action.SKIP, GtMapPolicy.action("scanner"));
        assertEquals(GtMapPolicy.Action.EXCLUDED_TO_OTHER, GtMapPolicy.action("cokeoven"));
        assertEquals(GtMapPolicy.Action.FAKE_ALLOWED, GtMapPolicy.action("rockbreaker"));
        assertEquals(GtMapPolicy.Action.RECYCLE, GtMapPolicy.action("recycler"));
        assertThrows(UnsupportedOperationException.class, () -> GtMapPolicy.SKIP.add("x"));
        assertThrows(UnsupportedOperationException.class, () -> GtMapPolicy.EXCLUDED_TO_OTHER.add("x"));
    }

    @Test
    void fakePolicyAllowsOnlyRegisteredFakeMapsWithInputsAndRejectsOtherFakes() {
        GtMapScan rockbreaker = map("gt.recipe.rockbreaker", "rock", true);
        GtRecipeReadResult allowed = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(rockbreaker), List.of(), GtRecipeReadTest.Fixtures.circuits()), "fake-allowed");
        Recipe rock = allowed.catalog().recipes().get(0);
        assertEquals("gt.rockbreaker", rock.machineGroup());
        assertTrue(rock.conditions().requireFormedStructure());
        assertTrue(rock.conditions().requireMaintenance());
        assertTrue(allowed.catalog().diagnostics().isEmpty());
        GtRawRecipe passive = new GtRawRecipe("passive", List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(), List.of(),
                0L, 32L, 20, true, false, true, false);
        GtRecipeReadResult passiveResult = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(new GtMapScan("gt.recipe.treefarm", List.of(passive))), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "fake-treefarm");
        assertTrue(passiveResult.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.passive_output_unsupported",
                passiveResult.catalog().diagnostics().get(0).messageKey());
        GtRecipeReadResult disallowed = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.macerator", "fake-normal", true)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "fake-disallowed");
        assertTrue(disallowed.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.fake_recipe",
                disallowed.catalog().diagnostics().get(0).messageKey());
        GtRecipeReadResult normal = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.macerator", "normal", false)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "normal");
        assertEquals(1, normal.catalog().recipes().size());
    }

    @Test
    void recyclerAndDisassemblerFlagsArePolicyDerived() {
        GtRecipeReadResult recycler = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.recycler", "recycle", false)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "recycle");
        Recipe recyclerRecipe = recycler.catalog().recipes().get(0);
        assertEquals(Set.of(RecipeFlag.RECYCLE), recyclerRecipe.flags());
        assertEquals("gt.recycler", recyclerRecipe.machineGroup());
        GtRecipeReadResult disassembler = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.disassembler", "disassemble", false)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "disassemble");
        Recipe disRecipe = disassembler.catalog().recipes().get(0);
        assertEquals(Set.of(RecipeFlag.DISASSEMBLY), disRecipe.flags());
        GtRecipeReadResult plain = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.macerator", "plain", false)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "plain");
        assertTrue(plain.catalog().recipes().get(0).flags().isEmpty());
    }

    @Test
    void assemblylineUsesRealMapSlotNameGroupAndMultiblockConditions() {
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(map("gt.recipe.assemblyline", "al-line", false)), List.of(),
                GtRecipeReadTest.Fixtures.circuits()), "assemblyline");
        Recipe recipe = result.catalog().recipes().get(0);
        assertEquals("gt.assemblyline", recipe.machineGroup());
        assertEquals("gt.recipe", recipe.sourceId());
        assertEquals(RecipeKind.MACHINE, recipe.kind());
        assertTrue(recipe.conditions().requireFormedStructure());
        assertTrue(recipe.conditions().requireMaintenance());
        assertEquals(Set.of("gt.assemblyline"), recipe.conditions().allowedMachineIds());
        assertEquals(32L, result.layouts().layoutOf(recipe.id()).orElseThrow().euT());
        assertEquals("assemblyline", result.layouts().layoutOf(recipe.id()).orElseThrow().mapKey());
        GtMachineGroupTable.Entry entry = GtMachineGroupTable.find("assemblyline").orElseThrow();
        assertEquals("gt.assemblyline", entry.machineGroup());
        assertTrue(entry.multiblock());
        assertTrue(entry.requireMaintenance());
        // Frozen table contains the canonical special-slot rule families.
        assertEquals(GtSpecialSlotRule.CATALYST_ALTERNATIVES,
                GtMachineGroupTable.find("formingpress").orElseThrow().specialSlot());
        assertEquals(GtSpecialSlotRule.TOOL_USE, GtMachineGroupTable.find("forgehammer").orElseThrow().specialSlot());
        assertEquals(GtSpecialSlotRule.CONTROLLER_SLOT, GtMachineGroupTable.find("cal").orElseThrow().specialSlot());
        assertEquals(GtSpecialSlotRule.CONTROLLER_SLOT,
                GtMachineGroupTable.find("bacteriavat").orElseThrow().specialSlot());
        assertThrows(UnsupportedOperationException.class, () -> GtMachineGroupTable.frozen().clear());
    }

    @Test
    void collidingNormalizedMapKeysDropBothGroupsAndReportOneAggregatedError() {
        GtMapScan first = map("gt.recipe.Foo---Bar", "first", false);
        GtMapScan second = map("bw.recipe.foo_bar", "second", false);
        GtMapScan unaffected = map("gt.recipe.macerator", "ok", false);
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(new GtRecipeSnapshot(1L,
                List.of(first, second, unaffected), List.of(), GtRecipeReadTest.Fixtures.circuits()), "collision");
        assertEquals(1, result.catalog().recipes().size());
        assertEquals("gt.macerator", result.catalog().recipes().get(0).machineGroup());
        assertEquals(List.of("gt.macerator"), result.groups());
        assertEquals(1, result.issues().size());
        GtScanIssue issue = result.issues().get(0);
        assertEquals(PlanSeverity.ERROR, issue.severity());
        assertEquals("rts.automation.recipe.gt.diag.map_key_collision", issue.messageKey());
        assertEquals("foo_bar", issue.args().get("mapKey"));
        assertEquals(2, issue.args().get("count"));
        assertEquals("bw.recipe.foo_bar,gt.recipe.Foo---Bar", issue.args().get("sample"));
        assertEquals(1, result.catalog().diagnostics().size());
        assertEquals("foo_bar", result.catalog().diagnostics().get(0).nodeKey());
        assertEquals("RTS-PLAN-002", result.catalog().diagnostics().get(0).code());
    }
}
