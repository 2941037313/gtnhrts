package com.gtnhrts.rts.automation.recipe.gt;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class GtRecipeBoundaryTest {
    private static final ItemKey IN = GtRecipeReadTest.Fixtures.item("test:in");
    private static final ItemKey OUT = GtRecipeReadTest.Fixtures.item("test:out");

    private static GtRawRecipe valid(String key) {
        return GtRecipeReadTest.Fixtures.raw(key, List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 32L, 20);
    }

    private static GtMapScan map(String mapKey, String rawKey) {
        return new GtMapScan("gt.recipe." + mapKey, List.of(valid(rawKey)));
    }

    private static GtRecipeSnapshot snapshot(List<GtMapScan> maps, List<GtScanIssue> issues) {
        return new GtRecipeSnapshot(7L, maps, issues, GtRecipeReadTest.Fixtures.circuits());
    }

    @Test
    void perMapRecipeLimitRejectsWholeMapAndReportsError() {
        GtReadLimits limits = new GtReadLimits(256, 1, 20_000, 64, 24, 16);
        GtRecipeSnapshot snap = snapshot(List.of(new GtMapScan("gt.recipe.macerator",
                List.of(valid("one"), valid("two")))), List.of());
        GtRecipeReadResult result = new GtRecipeReader(c -> snap)
                .readAll(GtRecipeReadTest.Fixtures.ctx("per-map-limit", limits));
        assertTrue(result.catalog().recipes().isEmpty());
        assertTrue(result.groups().isEmpty());
        assertEquals(1, result.issues().size());
        GtScanIssue issue = result.issues().get(0);
        assertEquals(PlanSeverity.ERROR, issue.severity());
        assertEquals("rts.automation.recipe.gt.diag.limit_exceeded", issue.messageKey());
        assertEquals("macerator", issue.args().get("mapKey"));
        assertEquals(2, issue.args().get("count"));
        assertEquals(1, issue.args().get("limit"));
        assertEquals(1, result.catalog().diagnostics().size());
        assertEquals("RTS-PLAN-002", result.catalog().diagnostics().get(0).code());
        assertEquals("macerator", result.catalog().diagnostics().get(0).nodeKey());
    }

    @Test
    void totalRecipeLimitStopsAtMapBoundaryInMapKeyOrder() {
        GtReadLimits limits = new GtReadLimits(256, 2_000, 1, 64, 24, 16);
        // mapKey order: compressor < macerator
        GtRecipeSnapshot snap = snapshot(List.of(map("macerator", "mac"), map("compressor", "comp")), List.of());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snap, "total-limit");
        assertEquals(2, result.catalog().recipes().size());
        GtRecipeReadResult limited = new GtRecipeReader(c -> snap)
                .readAll(GtRecipeReadTest.Fixtures.ctx("total-limit", limits));
        assertEquals(1, limited.catalog().recipes().size());
        assertEquals("gt.compressor", limited.catalog().recipes().get(0).machineGroup());
        assertEquals(List.of("gt.compressor"), limited.groups());
        GtScanIssue issue = limited.issues().get(0);
        assertEquals(PlanSeverity.ERROR, issue.severity());
        assertEquals("rts.automation.recipe.gt.diag.limit_exceeded", issue.messageKey());
        assertEquals("macerator", issue.args().get("mapKey"));
        assertEquals(2, issue.args().get("count"));
        assertEquals(1, issue.args().get("limit"));
        assertEquals("macerator", result.catalog().diagnostics().isEmpty()
                ? limited.catalog().diagnostics().get(0).nodeKey() : "unexpected");
    }

    @Test
    void maxMapsAndMaxIssuesLimitsAreExplicitErrorDiagnostics() {
        GtRecipeSnapshot snap = snapshot(List.of(map("macerator", "mac"), map("compressor", "comp")), List.of());
        GtRecipeReadResult oneMap = new GtRecipeReader(c -> snap)
                .readAll(GtRecipeReadTest.Fixtures.ctx("one-map", new GtReadLimits(1, 2_000, 20_000, 64, 24, 16)));
        assertEquals(1, oneMap.catalog().recipes().size());
        assertEquals("gt.compressor", oneMap.catalog().recipes().get(0).machineGroup());
        GtScanIssue mapLimit = oneMap.issues().get(0);
        assertEquals("rts.automation.recipe.gt.diag.limit_exceeded", mapLimit.messageKey());
        assertEquals("macerator", mapLimit.args().get("mapKey"));
        assertEquals(2, mapLimit.args().get("count"));
        assertEquals(1, mapLimit.args().get("limit"));
        GtRawRecipe hidden = new GtRawRecipe("hidden", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), List.of(), List.of(), List.of(), List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)),
                List.of(), List.of(), List.of(), List.of(), 0L, 32L, 10, true, true, false, false);
        GtRawRecipe hidden2 = new GtRawRecipe("hidden2", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), List.of(), List.of(), List.of(), List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)),
                List.of(), List.of(), List.of(), List.of(), 0L, 32L, 10, true, true, false, false);
        GtRecipeSnapshot issueSnap = snapshot(List.of(
                new GtMapScan("gt.recipe.macerator", List.of(hidden)),
                new GtMapScan("gt.recipe.compressor", List.of(hidden2, valid("hidden-valid")))), List.of());
        GtRecipeReadResult issuesLimited = new GtRecipeReader(c -> issueSnap)
                .readAll(GtRecipeReadTest.Fixtures.ctx("one-issue", new GtReadLimits(256, 2_000, 20_000, 1, 24, 16)));
        assertEquals(1, issuesLimited.issues().size());
        assertEquals("rts.automation.recipe.gt.diag.limit_exceeded",
                issuesLimited.issues().get(0).messageKey());
        assertEquals(PlanSeverity.ERROR, issuesLimited.issues().get(0).severity());
        assertEquals(1, issuesLimited.catalog().diagnostics().size());
        assertEquals("rts.automation.recipe.gt.diag.limit_exceeded",
                issuesLimited.catalog().diagnostics().get(0).messageKey());
        // one valid compressor recipe is still published while the map issues are capped.
        assertEquals(1, issuesLimited.catalog().recipes().size());
    }

    @Test
    void unavailableGtApiIsExplicitAndSourceIsUnavailableButOtherReadsStayEmptySafe() {
        GtScanIssue incompatible = GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "gt_api_incompatible",
                "gt.recipe", Map.of("sample", "RecipeMap.ALL_RECIPE_MAPS"));
        GtRecipeSnapshot snap = snapshot(List.of(map("macerator", "mac")), List.of(incompatible));
        GtRecipeReader reader = new GtRecipeReader(c -> snap);
        GtReadContext ctx = GtRecipeReadTest.Fixtures.ctx("incompatible");
        GtRecipeSource source = (GtRecipeSource) reader.sources(ctx).get(0);
        assertEquals(1, reader.sources(ctx).size());
        assertEquals(3L, source.revision());
        assertFalse(source.available());
        RecipeCatalog fromSource = source.read();
        assertTrue(fromSource.recipes().isEmpty());
        assertEquals(1, fromSource.diagnostics().size());
        assertEquals("rts.automation.recipe.gt.diag.gt_api_incompatible",
                fromSource.diagnostics().get(0).messageKey());
        assertEquals(PlanSeverity.ERROR, fromSource.diagnostics().get(0).severity());
        assertTrue(reader.readAll(ctx).catalog().recipes().isEmpty());
        assertTrue(reader.readMap("macerator", ctx).catalog().recipes().isEmpty());
    }

    @Test
    void badEntriesAreIsolatedWhileValidRecipesAndOtherProvidersRemainMapped() {
        GtRawRecipe bad = GtRecipeReadTest.Fixtures.full("bad",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(0),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(),
                List.of(), 0L, 32L, 0, true, false, false, false);
        GtRawRecipe good = valid("good");
        GtRecipeSnapshot snap = snapshot(List.of(
                new GtMapScan("gt.recipe.macerator", List.of(bad, good)),
                new GtMapScan("gt.recipe.compressor", List.of(good))),
                List.of(GtRecipeDiagnostics.issue(PlanSeverity.ERROR, "map_scan_failed", "broken",
                        Map.of("sample", "gt.recipe.broken"))));
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snap, "isolation");
        assertEquals(2, result.catalog().recipes().size());
        assertEquals(Set.of("gt.compressor", "gt.macerator"),
                result.catalog().recipes().stream().map(Recipe::machineGroup).collect(java.util.stream.Collectors.toSet()));
        Map<String, String> byKey = new LinkedHashMap<>();
        for (GtScanIssue issue : result.issues()) byKey.put(issue.args().get("mapKey") + "|" + issue.messageKey(), issue.severity().name());
        assertEquals("ERROR", byKey.get("broken|rts.automation.recipe.gt.diag.map_scan_failed"));
        assertEquals("WARN", byKey.get("macerator|rts.automation.recipe.gt.diag.missing_duration"));
        assertEquals(2, result.issues().size());
        assertEquals(2, result.layouts().all().size());
    }

    @Test
    void disabledHiddenNbtWildcardTierAndInvalidInputOutputCasesFailClosed() {
        GtRawRecipe disabled = new GtRawRecipe("disabled", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(), List.of(),
                0L, 32L, 10, false, false, false, false);
        GtRawRecipe hidden = new GtRawRecipe("hidden", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(), List.of(),
                0L, 32L, 10, true, true, false, false);
        GtRawRecipe nbt = new GtRawRecipe("nbt", List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(), List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(), List.of(),
                0L, 32L, 10, true, false, false, true);
        GtRawRecipe wildcard = GtRecipeReadTest.Fixtures.raw("wildcard",
                List.of(GtRecipeReadTest.Fixtures.stack(GtRecipeReadTest.Fixtures.item("test:ore", 32767), 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 32L, 10);
        GtRawRecipe zeroInput = GtRecipeReadTest.Fixtures.raw("zero-input",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 0)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 32L, 10);
        GtRawRecipe zeroOutput = GtRecipeReadTest.Fixtures.raw("zero-output",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 0)), 32L, 10);
        GtRawRecipe tooHighVoltage = GtRecipeReadTest.Fixtures.raw("too-high-voltage",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 2_097_153L, 10);
        GtRawRecipe zeroVoltage = GtRecipeReadTest.Fixtures.raw("zero-voltage",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), 0L, 10);
        GtRawRecipe lowVoltage = GtRecipeReadTest.Fixtures.raw("low-voltage",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), -512L, 11);
        GtRecipeSnapshot snap = snapshot(List.of(new GtMapScan("gt.recipe.macerator",
                List.of(disabled, hidden, nbt, wildcard, zeroInput, zeroOutput, tooHighVoltage,
                        zeroVoltage, lowVoltage))), List.of());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snap, "fail-closed");
        assertEquals(2, result.catalog().recipes().size());
        for (Recipe recipe : result.catalog().recipes()) {
            assertEquals(0, recipe.conditions().minTier());
        }
        Map<String, GtScanIssue> byMessage = new LinkedHashMap<>();
        for (GtScanIssue issue : result.issues()) byMessage.put(issue.messageKey().substring(issue.messageKey().lastIndexOf('.') + 1), issue);
        assertTrue(byMessage.containsKey("disabled_or_hidden"));
        assertEquals(2, byMessage.get("disabled_or_hidden").args().get("count"));
        assertTrue(byMessage.containsKey("unreadable_nbt"));
        assertTrue(byMessage.containsKey("unreadable_input"));
        assertEquals(2, byMessage.get("unreadable_input").args().get("count"));
        assertTrue(byMessage.containsKey("empty_output"));
        assertTrue(byMessage.containsKey("tier_out_of_range"));
        // 零/负 mEUt 的两个配方确实发布；超高压配方被拒。
        assertEquals(5, result.issues().size());
    }

    @Test
    void specialAlternativeLimitAndImmutableTablesAreEnforced() {
        GtRawSpecialSlot twoAlts = new GtRawSpecialSlot(List.of(
                GtRecipeReadTest.Fixtures.item("test:a"), GtRecipeReadTest.Fixtures.item("test:b")));
        GtRawRecipe raw = GtRecipeReadTest.Fixtures.full("alts",
                List.of(GtRecipeReadTest.Fixtures.stack(IN, 1)), List.of(),
                List.of(), List.of(), List.of(),
                List.of(GtRecipeReadTest.Fixtures.stack(OUT, 1)), List.of(), List.of(), List.of(),
                List.of(twoAlts), 0L, 32L, 10, true, false, false, false);
        GtRecipeSnapshot snap = snapshot(List.of(new GtMapScan("gt.recipe.formingpress", List.of(raw))), List.of());
        GtRecipeReadResult limited = new GtRecipeReader(c -> snap)
                .readAll(GtRecipeReadTest.Fixtures.ctx("alt-limit", new GtReadLimits(256, 2_000, 20_000, 64, 24, 1)));
        assertTrue(limited.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.gt.diag.unreadable_input", limited.issues().get(0).messageKey());
        GtCircuitTable table = GtRecipeReadTest.Fixtures.circuits();
        assertThrows(UnsupportedOperationException.class, () -> table.entries().clear());
        assertTrue(table.configOf(GtRecipeReadTest.Fixtures.item("test:circuit", 1)).isPresent());
        assertTrue(table.configOf(GtRecipeReadTest.Fixtures.item("test:absent", 0)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new GtReadLimits(0, 1, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new GtReadContext("", 0, 0,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), GtReadLimits.standard()));
    }

    @Test
    void readsAreUncachedAndRescanCurrentGtRegistryState() {
        AtomicReference<GtRecipeSnapshot> current = new AtomicReference<>(
                snapshot(List.of(map("macerator", "first")), List.of()));
        int[] scans = {0};
        GtRecipeReader reader = new GtRecipeReader(ctx -> {
            scans[0]++;
            return current.get();
        });
        GtReadContext ctx = GtRecipeReadTest.Fixtures.ctx("gt-nocache");
        GtRecipeReadResult first = reader.readAll(ctx);
        assertEquals(1, scans[0]);
        assertEquals("gt.macerator", first.catalog().recipes().get(0).machineGroup());
        current.set(snapshot(List.of(map("compressor", "second")), List.of()));
        GtRecipeReadResult second = reader.readAll(ctx);
        assertEquals(2, scans[0]);
        assertNotEquals(first.catalog().recipes().get(0).id(), second.catalog().recipes().get(0).id());
        assertEquals("gt.compressor", second.catalog().recipes().get(0).machineGroup());
        assertEquals(1, second.catalog().recipes().size());
        GtRecipeSource source = (GtRecipeSource) reader.sources(ctx).get(0);
        assertEquals(3, scans[0]);
        source.read();
        assertEquals(4, scans[0]);
        source.read();
        assertEquals(5, scans[0]);
        assertEquals(1, reader.sources(ctx).size());
    }

    @Test
    void realScannerSmokeReturnsFailClosedSnapshotWithoutThrowing() {
        GtRecipeSnapshot snapshot = new McGtRecipeScanner()
                .scan(GtRecipeReadTest.Fixtures.ctx("real-gt-smoke"));
        assertNotNull(snapshot);
        assertEquals(99L, snapshot.observedAtTick());
        GtRecipeReadResult result = GtRecipeReadTest.Fixtures.read(snapshot, "real-gt-smoke");
        assertNotNull(result.catalog());
        assertTrue(result.catalog().diagnostics().stream().allMatch(d ->
                d.code().equals("RTS-PLAN-002") && d.stageIndex() == -1));
    }
}
