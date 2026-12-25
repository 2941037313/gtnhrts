package com.gtnhrts.rts.automation.recipe.vanilla;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

final class VanillaRecipeBoundaryTest {
    private static RawCraftingEntry shapedOne(String outputId) {
        ItemKey a = VanillaCraftingReadTest.Fixtures.item("test:a");
        return new RawCraftingEntry(RawCraftingEntry.Shape.SHAPED, 2, 2,
                List.of(List.of(a), List.of(), List.of(), List.of(a)),
                VanillaCraftingReadTest.Fixtures.item(outputId), 1);
    }

    @Test
    void maxRecipesKeepsSortedPrefixAndReportsLimitExceeded() {
        RawCraftingEntry a = shapedOne("test:out_a");
        RawCraftingEntry b = shapedOne("test:out_b");
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(1L, List.of(a, b), List.of(), List.of(),
                List.of(), List.of(), List.of());
        RecipeCatalog full = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("full")).catalog();
        assertEquals(2, full.recipes().size());
        RecipeCatalog limited = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("limit",
                        new VanillaReadLimits(1, 64, 100))).catalog();
        assertEquals(1, limited.recipes().size());
        assertEquals(full.recipes().get(0), limited.recipes().get(0));
        var diag = limited.diagnostics().stream().filter(d -> d.messageKey().endsWith(".limit_exceeded"))
                .findFirst().orElseThrow();
        assertEquals(PlanSeverity.ERROR, diag.severity());
        assertEquals(2, diag.args().get("count"));
        assertEquals(1, diag.args().get("limit"));
        assertEquals("vanilla", diag.nodeKey());
    }

    @Test
    void maxIssuesCapsDiagnosticsAndAppendsDeterministicLimitDiagnostic() {
        List<VanillaScanIssue> issues = List.of(
                VanillaRecipeDiagnostics.issue(PlanSeverity.WARN, "unreadable_input", "vanilla.crafting",
                        Map.of("sample", "x")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.ERROR, "scan_failed", "vanilla.furnace",
                        Map.of("sample", "y")),
                VanillaRecipeDiagnostics.issue(PlanSeverity.INFO, "provider_unavailable", "ic2",
                        Map.of("sample", "z")));
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(2L, List.of(), List.of(), List.of(),
                List.of(), List.of(), issues);
        RecipeCatalog catalog = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("issues",
                        new VanillaReadLimits(100, 1, 100))).catalog();
        assertTrue(catalog.recipes().isEmpty());
        assertEquals(1, catalog.diagnostics().size());
        PlanDiagnostic only = catalog.diagnostics().get(0);
        assertEquals(PlanSeverity.ERROR, only.severity());
        assertEquals("rts.automation.recipe.vanilla.diag.limit_exceeded", only.messageKey());
    }

    @Test
    void badEntryIsIsolatedAndValidRecipeStillMaps() {
        RawCraftingEntry bad = new RawCraftingEntry(RawCraftingEntry.Shape.SHAPELESS, 0, 0,
                List.of(List.of()), VanillaCraftingReadTest.Fixtures.item("test:out"), 1);
        RawCraftingEntry good = shapedOne("test:out");
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(3L, List.of(bad, good), List.of(), List.of(),
                List.of(), List.of(), List.of());
        RecipeCatalog catalog = VanillaCraftingReadTest.Fixtures.reader(snap)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("isolate")).catalog();
        assertEquals(1, catalog.recipes().size());
        assertEquals(1, catalog.diagnostics().size());
        assertEquals("rts.automation.recipe.vanilla.diag.unreadable_input", catalog.diagnostics().get(0).messageKey());
    }

    @Test
    void providerAvailabilityAndSourcesContractAreExplicitAndUnavailableIsNotNoRecipes() {
        RawCraftingEntry good = shapedOne("test:out");
        VanillaRecipeSnapshot snap = new VanillaRecipeSnapshot(4L, List.of(good), List.of(), List.of(),
                List.of(), List.of(), List.of(VanillaRecipeDiagnostics.issue(PlanSeverity.INFO,
                "provider_unavailable", "ic2", Map.of("sample", "ic2"))));
        VanillaRecipeReader reader = VanillaCraftingReadTest.Fixtures.reader(snap);
        RecipeReadContext ctx = VanillaCraftingReadTest.Fixtures.ctx("sources");
        List<RecipeSource> sources = reader.sources(ctx);
        assertEquals(List.of("vanilla.crafting", "vanilla.furnace", "ic2", "custom.workbench"),
                sources.stream().map(RecipeSource::sourceId).toList());
        assertTrue(sources.stream().allMatch(s -> s.revision() == ctx.revision()));
        assertTrue(sources.get(0).available());
        assertTrue(sources.get(1).available());
        assertFalse(sources.get(2).available());
        assertTrue(sources.get(3).available());
        RecipeCatalog ic2Catalog = sources.get(2).read();
        assertTrue(ic2Catalog.recipes().isEmpty());
        assertEquals(1, ic2Catalog.diagnostics().size());
        assertEquals(PlanSeverity.INFO, ic2Catalog.diagnostics().get(0).severity());
        assertEquals("rts.automation.recipe.vanilla.diag.provider_unavailable",
                ic2Catalog.diagnostics().get(0).messageKey());
        RecipeCatalog vanillaCatalog = sources.get(0).read();
        assertEquals(1, vanillaCatalog.recipes().size());
        assertTrue(vanillaCatalog.diagnostics().isEmpty());
        assertTrue(reader.readProvider("ic2", ctx).catalog().recipes().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> reader.readProvider("bad.source", ctx));
        assertThrows(NullPointerException.class, () -> reader.readAll(null));
        assertThrows(IllegalArgumentException.class, () -> new VanillaReadLimits(0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new RecipeReadContext("", 0, 0,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), VanillaReadLimits.standard()));
    }

    @Test
    void readsAreUncachedAndRescanCurrentProviderState() {
        AtomicReference<VanillaRecipeSnapshot> current = new AtomicReference<>(
                new VanillaRecipeSnapshot(1L, List.of(shapedOne("test:out_a")), List.of(), List.of(),
                        List.of(), List.of(), List.of()));
        int[] scans = {0};
        VanillaRecipeReader reader = new VanillaRecipeReader(ctx -> {
            scans[0]++;
            return current.get();
        });
        RecipeReadContext ctx = VanillaCraftingReadTest.Fixtures.ctx("nocache");
        RecipeCatalog first = reader.readAll(ctx).catalog();
        assertEquals(1, scans[0]);
        assertEquals(1, first.recipes().size());
        current.set(new VanillaRecipeSnapshot(2L, List.of(shapedOne("test:out_b")), List.of(), List.of(),
                List.of(), List.of(), List.of()));
        RecipeCatalog second = reader.readAll(ctx).catalog();
        assertEquals(2, scans[0]);
        assertEquals(1, second.recipes().size());
        assertNotEquals(first.recipes().get(0).id(), second.recipes().get(0).id());
        List<RecipeSource> sourceList = reader.sources(ctx);
        assertEquals(3, scans[0]);
        sourceList.get(0).read();
        assertEquals(4, scans[0]);
        RecipeCatalog refreshed = sourceList.get(0).read();
        assertEquals(5, scans[0]);
        assertEquals(second.recipes().get(0).id(), refreshed.recipes().get(0).id());
        assertEquals(1, refreshed.recipes().size());
    }

    @Test
    void realScannerDegradesFailClosedWithoutInitializingClientOrWritingRegistries() {
        VanillaRecipeSnapshot snapshot = new McVanillaRecipeScanner()
                .scan(VanillaCraftingReadTest.Fixtures.ctx("real-smoke"));
        assertNotNull(snapshot);
        assertEquals(77L, snapshot.observedAtTick());
        RecipeCatalog catalog = VanillaCraftingReadTest.Fixtures.reader(snapshot)
                .readAll(VanillaCraftingReadTest.Fixtures.ctx("real-smoke")).catalog();
        assertNotNull(catalog);
        assertTrue(catalog.diagnostics().stream().allMatch(d -> d.code().equals("RTS-PLAN-002")
                && d.stageIndex() == -1));
    }
}
