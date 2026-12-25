package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class CustomWorkbenchReadTest {
    @Test
    void staticCustomShapedAndShapelessRecipesKeepOwnerLayoutAndSource() {
        ItemKey a = VanillaCraftingReadTest.Fixtures.item("test:a");
        ItemKey b = VanillaCraftingReadTest.Fixtures.item("test:b");
        ItemKey out = VanillaCraftingReadTest.Fixtures.item("test:custom_out");
        RawCustomEntry shaped = new RawCustomEntry("MyMod", RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(a), List.of(), List.of(), List.of(b, a)), out, 1);
        RawCustomEntry shapeless = new RawCustomEntry("Builder", RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of(a), List.of(b)), out, 2);
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(10L, List.of(), List.of(shaped, shapeless),
                List.of(), List.of(), List.of(), List.of());
        VanillaRecipeReadResult result = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("custom"));
        assertEquals(2, result.catalog().recipes().size());
        Recipe shapedRecipe = result.catalog().recipes().stream()
                .filter(r -> r.id().canonical().startsWith("custom_workbench:mymod/")).findFirst().orElseThrow();
        assertEquals("custom.workbench", shapedRecipe.sourceId());
        assertEquals(RecipeKind.CRAFTING, shapedRecipe.kind());
        assertEquals("crafting.table", shapedRecipe.machineGroup());
        assertEquals(0, shapedRecipe.durationTicks());
        assertTrue(shapedRecipe.id().canonical().matches("custom_workbench:mymod/[0-9a-f]{16}"));
        assertEquals(2, shapedRecipe.inputs().size());
        assertEquals(List.of(a), shapedRecipe.inputs().get(0).anyOfItems());
        assertEquals(List.of(a, b), shapedRecipe.inputs().get(1).anyOfItems());
        assertEquals(OutputRole.PRIMARY, shapedRecipe.outputs().get(0).role());
        assertEquals(1, shapedRecipe.outputs().get(0).count());
        CraftingGridLayout layout = result.layouts().layoutOf(shapedRecipe.id()).orElseThrow();
        assertEquals(List.of(0, -1, -1, 1), layout.slotToInput());
        Recipe shapelessRecipe = result.catalog().recipes().stream()
                .filter(r -> r.id().canonical().startsWith("custom_workbench:builder/")).findFirst().orElseThrow();
        assertTrue(shapelessRecipe.id().canonical().matches("custom_workbench:builder/[0-9a-f]{16}"));
        assertEquals(2, shapelessRecipe.inputs().size());
        assertEquals(2, shapelessRecipe.outputs().get(0).count());
        assertTrue(result.layouts().layoutOf(shapelessRecipe.id()).isEmpty());
        assertEquals(1, result.layouts().all().size());
        assertTrue(result.catalog().diagnostics().isEmpty());
    }

    @Test
    void scannerReportedDynamicNonStaticAndUnreadableCustomEntriesAreReportedAndSkipped() {
        ItemKey a = VanillaCraftingReadTest.Fixtures.item("test:a");
        ItemKey out = VanillaCraftingReadTest.Fixtures.item("test:out");
        RawCustomEntry unreadable = new RawCustomEntry("Owner", RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of()), out, 1);
        List<VanillaScanIssue> issues = List.of(
                VanillaRecipeDiagnostics.issue(PlanSeverity.INFO, "unsupported_dynamic_output",
                        "custom.workbench", Map.of("sample", "DynamicRecipe")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "non_static_output",
                        "custom.workbench", Map.of("sample", "UnstableRecipe")));
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(11L, List.of(), List.of(unreadable),
                List.of(), List.of(), List.of(), issues);
        RecipeCatalog catalog = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("custom-issues")).catalog();
        assertTrue(catalog.recipes().isEmpty());
        var dynamic = catalog.diagnostics().stream().filter(d -> d.messageKey().endsWith(".unsupported_dynamic_output"))
                .findFirst().orElseThrow();
        assertEquals(PlanSeverity.INFO, dynamic.severity());
        assertEquals("DynamicRecipe", dynamic.args().get("sample"));
        var unstable = catalog.diagnostics().stream().filter(d -> d.messageKey().endsWith(".non_static_output"))
                .findFirst().orElseThrow();
        assertEquals(PlanSeverity.WARN, unstable.severity());
        assertEquals("UnstableRecipe", unstable.args().get("sample"));
        var unread = catalog.diagnostics().stream().filter(d -> d.messageKey().endsWith(".unreadable_input"))
                .findFirst().orElseThrow();
        assertEquals("custom.workbench", unread.nodeKey());
        assertEquals(1, unread.args().get("count"));
        assertTrue(catalog.diagnostics().stream().allMatch(d -> d.code().equals("RTS-PLAN-002")
                && d.nodeKey().equals("custom.workbench") && d.stageIndex() == -1));
    }

    @Test
    void ownerIsLowercaseNormalizedAndInvalidOwnerIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RawCustomEntry("bad:owner",
                RawCraftingEntry.Shape.SHAPELESS, 0, 0, List.of(List.of(VanillaCraftingReadTest.Fixtures.item("test:a"))),
                VanillaCraftingReadTest.Fixtures.item("test:out"), 1));
        assertThrows(IllegalArgumentException.class, () -> new RawCustomEntry("",
                RawCraftingEntry.Shape.SHAPELESS, 0, 0, List.of(List.of(VanillaCraftingReadTest.Fixtures.item("test:a"))),
                VanillaCraftingReadTest.Fixtures.item("test:out"), 1));
        RawCustomEntry normalized = new RawCustomEntry("  Mod.Owner  ", RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of(VanillaCraftingReadTest.Fixtures.item("test:a"))),
                VanillaCraftingReadTest.Fixtures.item("test:out"), 1);
        assertEquals("mod.owner", normalized.ownerId());
    }
}
