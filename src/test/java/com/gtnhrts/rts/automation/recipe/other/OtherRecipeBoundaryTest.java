package com.gtnhrts.rts.automation.recipe.other;

import static com.gtnhrts.rts.automation.recipe.other.TinkersSmelteryReadTest.Fixtures;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.*;
import com.gtnhrts.rts.api.resource.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class OtherRecipeBoundaryTest {
    private static OtherRawRecipe tinkersRaw() {
        ItemKey ore = Fixtures.item("test:ore");
        FluidKey molten = Fixtures.fluid("test:molten");
        FluidKey lava = Fixtures.fluid("minecraft:lava");
        return Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(ore, 1, 0, 1)),
                List.of(Fixtures.fluidOutput(molten, 144, 0, OutputRole.PRIMARY)), 40,
                Fixtures.allowedConditions("tinkers.smeltery", true, false), Fixtures.tinkersFuel(lava));
    }

    private static OtherRawRecipe waterRaw() {
        ItemKey empty = Fixtures.item("test:empty");
        ItemKey filled = Fixtures.item("test:water_filled");
        Map<String, String> hints = new LinkedHashMap<>();
        hints.put("emptyContainer", empty.canonical());
        hints.put("filledContainer", filled.canonical());
        hints.put("containedFluidMb", "1000");
        return Fixtures.raw("water.fill", RecipeKind.CUSTOM,
                List.of(Fixtures.consumeItem(empty, 1, 0, 1)),
                List.of(Fixtures.itemOutput(filled, 1, 0, OutputRole.PRIMARY)), 0,
                Fixtures.allowedConditions("water.source", false, false), null, Set.of(), hints,
                OtherRawRecipe.VERIFIED);
    }

    private static OtherScanIssue issue(PlanSeverity severity, String reason, String sourceId, Map<String, Object> args) {
        return OtherRecipeDiagnostics.issue(severity, reason, sourceId, args);
    }

    @Test
    void sourceTableLimitationsCodecRawValuesDiagnosticsAndLayoutIndexAreFrozenAndValidated() {
        assertEquals(List.of("tinkers.smeltery", "railcraft.coke_oven", "gt.cokeoven",
                "gt.industrialcokeoven", "nasa.workbench", "chisel", "cauldron", "water.fill"),
                OtherSourceTable.sourceIds());
        assertEquals(8, OtherSourceTable.all().size());
        assertEquals("tinkers.smeltery", OtherSourceTable.find("tinkers.smeltery").orElseThrow().machineGroup());
        assertEquals("gt.industrialchisel", OtherSourceTable.find("chisel").orElseThrow().machineGroup());
        assertEquals("water.source", OtherSourceTable.find("water.fill").orElseThrow().machineGroup());
        assertEquals(OtherSourceTable.ApiMode.GT_DIRECT, OtherSourceTable.find("gt.cokeoven").orElseThrow().apiMode());
        assertEquals(OtherSourceTable.ApiMode.COMPILE_ONLY,
                OtherSourceTable.find("railcraft.coke_oven").orElseThrow().apiMode());
        assertEquals(OtherSourceTable.ApiMode.REFLECTION,
                OtherSourceTable.find("tinkers.smeltery").orElseThrow().apiMode());
        assertTrue(OtherSourceTable.find("unknown").isEmpty());
        assertTrue(OtherSourceTable.find(null).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> OtherSourceTable.frozen().clear());
        assertThrows(UnsupportedOperationException.class, () -> OtherSourceTable.all().clear());
        for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
            Set<String> tableKeys = new LinkedHashSet<>(entry.limitations());
            Set<String> exported = new LinkedHashSet<>();
            for (OtherLimitation limitation : OtherRecipeLimitations.of(entry.sourceId())) exported.add(limitation.key());
            assertEquals(tableKeys, exported, entry.sourceId());
            assertFalse(entry.probeTargets().isEmpty());
            assertFalse(entry.requiredTargets().isEmpty());
            assertFalse(entry.versionProbe().isBlank());
        }
        assertThrows(UnsupportedOperationException.class, () -> OtherRecipeLimitations.all().clear());
        assertEquals(13, OtherRecipeLimitations.all().size());
        assertTrue(OtherRecipeLimitations.of("unknown").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeLimitations.of(null));
        assertEquals(10_000, OtherChanceCodec.decode(0));
        assertEquals(1, OtherChanceCodec.decode(1));
        assertEquals(10_000, OtherChanceCodec.decode(10_000));
        assertTrue(OtherChanceCodec.valid(0));
        assertTrue(OtherChanceCodec.valid(10_000));
        assertFalse(OtherChanceCodec.valid(-1));
        assertFalse(OtherChanceCodec.valid(10_001));
        assertThrows(IllegalArgumentException.class, () -> OtherChanceCodec.decode(-1));
        assertThrows(IllegalArgumentException.class, () -> OtherChanceCodec.decode(10_001));
        ItemKey input = Fixtures.item("test:input");
        OtherRawInput rawInput = Fixtures.consumeItem(input, 1, 0, 1);
        List<ItemKey> mutableItems = new ArrayList<>(List.of(input));
        OtherRawInput copied = Fixtures.input(mutableItems, List.of(), 1, IngredientUse.CONSUME, 0, 1, 0);
        mutableItems.add(Fixtures.item("test:other"));
        assertEquals(List.of(input), copied.anyOfItems());
        assertThrows(UnsupportedOperationException.class, () -> rawInput.anyOfItems().add(input));
        assertThrows(IllegalArgumentException.class, () -> new OtherRawInput(null, List.of(), 1,
                IngredientUse.CONSUME, 0, 0, 0));
        List<OtherFlagProbe> probe = List.of(new OtherFlagProbe(RecipeFlag.RECYCLE));
        Set<RecipeFlag> mutableFlags = new LinkedHashSet<>(List.of(RecipeFlag.RECYCLE));
        Map<String, String> mutableHints = new LinkedHashMap<>();
        mutableHints.put("gridWidth", "1");
        OtherRawRecipe raw = Fixtures.raw("nasa.workbench", RecipeKind.CUSTOM,
                List.of(rawInput), List.of(Fixtures.itemOutput(Fixtures.item("test:out"), 1, 0, OutputRole.PRIMARY)),
                0, Fixtures.baseConditions(), null, mutableFlags, mutableHints, OtherRawRecipe.VERIFIED);
        mutableFlags.add(RecipeFlag.MANUAL_ONLY);
        mutableHints.put("gridHeight", "1");
        assertEquals(Set.of(RecipeFlag.RECYCLE), raw.flags());
        assertEquals(Map.of("gridWidth", "1"), raw.layoutHints());
        assertThrows(UnsupportedOperationException.class, () -> raw.flags().add(RecipeFlag.RECYCLE));
        assertThrows(UnsupportedOperationException.class, () -> raw.layoutHints().put("x", "y"));
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeDiagnostics.diagnostic("RTS-PLAN-999",
                PlanSeverity.WARN, "reason", "source", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeDiagnostics.diagnostic(PlanSeverity.WARN,
                "reason", "source", Map.of("bad", true)));
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeDiagnostics.diagnostic(PlanSeverity.WARN,
                "reason", "source", Map.of("bad", 1L)));
        PlanDiagnostic diagnostic = OtherRecipeDiagnostics.diagnostic("RTS-PLAN-002", PlanSeverity.WARN,
                "unverified", "tinkers.smeltery", Map.of("sample", "x", "count", 2));
        assertEquals("RTS-PLAN-002", diagnostic.code());
        assertEquals("rts.automation.recipe.other.diag.unverified", diagnostic.messageKey());
        assertEquals(-1, diagnostic.stageIndex());
        assertEquals("tinkers.smeltery", diagnostic.nodeKey());
        assertThrows(UnsupportedOperationException.class, () -> diagnostic.args().put("x", "y"));
        assertTrue(probe.size() == 1);
        // Layout/index validation and immutable lookups.
        RecipeId id = RecipeId.parse("test:layout");
        OtherRecipeLayout layout = new OtherRecipeLayout(id, "nasa.workbench", 2, 1,
                List.of(-1, 0), null, null, null, null, null, 0);
        OtherRecipeLayoutIndex index = new OtherRecipeLayoutIndex(List.of(layout));
        assertEquals(layout, index.layoutOf(id).orElseThrow());
        assertTrue(index.layoutOf(RecipeId.parse("test:absent")).isEmpty());
        assertEquals(List.of(layout), index.all());
        assertEquals(index, new OtherRecipeLayoutIndex(List.of(layout)));
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeLayoutIndex(List.of(layout, layout)));
        assertThrows(UnsupportedOperationException.class, () -> index.all().clear());
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeLayout(id, "s", 2, 2, List.of(0), null, null, null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeLayout(id, "s", 2, 0, List.of(), null, null, null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeLayout(id, "s", 0, 0, List.of(0), null, null, null, null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeLayout(id, "s", 0, 0, List.of(), null, null, null, null, null, -1));
    }

    private record OtherFlagProbe(RecipeFlag flag) { }

    @Test
    void missingOptionalModsAndApiMismatchAreExplicitUnavailableNotNoRecipes() {
        List<OtherSourceStatus> statuses = new ArrayList<>();
        for (OtherSourceTable.Entry entry : OtherSourceTable.all()) {
            switch (entry.sourceId()) {
                case "tinkers.smeltery" -> statuses.add(OtherSourceStatus.unavailable(entry.sourceId(),
                        entry.apiMode(), "provider_unavailable", "unverified"));
                case "railcraft.coke_oven" -> statuses.add(OtherSourceStatus.unavailable(entry.sourceId(),
                        entry.apiMode(), "api_mismatch", "unverified"));
                case "nasa.workbench" -> statuses.add(OtherSourceStatus.unavailable(entry.sourceId(),
                        entry.apiMode(), "source_failed", "unverified"));
                case "water.fill" -> statuses.add(OtherSourceStatus.unavailable(entry.sourceId(),
                        entry.apiMode(), "provider_unavailable", "unverified"));
                default -> statuses.add(OtherSourceStatus.available(entry.sourceId(), entry.apiMode(), "fixture"));
            }
        }
        // Raw rows supplied for unavailable sources must not be published.
        OtherRecipeSnapshot snapshot = Fixtures.snapshot(List.of(tinkersRaw(), waterRaw()), statuses);
        OtherRecipeReader reader = Fixtures.reader(snapshot);
        OtherRecipeReadResult all = reader.readAll(Fixtures.ctx("unavailable"));
        assertTrue(all.catalog().recipes().isEmpty());
        assertTrue(all.layouts().all().isEmpty());
        assertEquals(8, all.statuses().size());
        Map<String, OtherSourceStatus> bySource = new LinkedHashMap<>();
        for (OtherSourceStatus status : all.statuses()) bySource.put(status.sourceId(), status);
        assertFalse(bySource.get("tinkers.smeltery").available());
        assertEquals("provider_unavailable", bySource.get("tinkers.smeltery").reason());
        assertEquals("api_mismatch", bySource.get("railcraft.coke_oven").reason());
        assertEquals("source_failed", bySource.get("nasa.workbench").reason());
        assertEquals("provider_unavailable", bySource.get("water.fill").reason());
        assertTrue(bySource.get("gt.cokeoven").available());
        Map<String, OtherScanIssue> issues = new LinkedHashMap<>();
        for (OtherScanIssue issue : all.issues()) issues.put(issue.sourceId() + "|" + issue.messageKey(), issue);
        assertEquals(PlanSeverity.WARN,
                issues.get("tinkers.smeltery|rts.automation.recipe.other.diag.provider_unavailable").severity());
        assertEquals(PlanSeverity.ERROR,
                issues.get("railcraft.coke_oven|rts.automation.recipe.other.diag.api_mismatch").severity());
        assertEquals(PlanSeverity.ERROR,
                issues.get("nasa.workbench|rts.automation.recipe.other.diag.source_failed").severity());
        assertEquals(PlanSeverity.WARN,
                issues.get("water.fill|rts.automation.recipe.other.diag.provider_unavailable").severity());
        assertEquals(4, all.issues().size());
        for (String source : List.of("tinkers.smeltery", "railcraft.coke_oven", "nasa.workbench", "water.fill")) {
            String reason = source.equals("railcraft.coke_oven") ? "api_mismatch"
                    : source.equals("nasa.workbench") ? "source_failed" : "provider_unavailable";
            PlanDiagnostic diagnostic = Fixtures.diagnostic(all, source, reason);
            assertEquals("RTS-PLAN-002", diagnostic.code());
            assertEquals(-1, diagnostic.stageIndex());
        }
        List<RecipeSource> sources = reader.sources(Fixtures.ctx("unavailable"));
        assertEquals(8, sources.size());
        for (RecipeSource source : sources) {
            assertEquals(7L, source.revision());
            boolean expected = !Set.of("tinkers.smeltery", "railcraft.coke_oven", "nasa.workbench", "water.fill")
                    .contains(source.sourceId());
            assertEquals(expected, source.available(), source.sourceId());
            RecipeCatalog catalog = source.read();
            assertTrue(catalog.recipes().isEmpty());
            if (!expected) {
                assertTrue(catalog.diagnostics().stream().anyMatch(d -> d.severity() != PlanSeverity.INFO),
                        "unavailable source must expose an explicit diagnostic: " + source.sourceId());
            } else {
                assertTrue(catalog.diagnostics().stream().noneMatch(d -> d.severity() != PlanSeverity.INFO));
            }
        }
    }

    @Test
    void maxRecipesPerSourceTotalInputsAlternativesAndIssuesAreExplicitErrors() {
        OtherReadLimits perSource = new OtherReadLimits(1, 20_000, 64, 16, 64);
        OtherRawRecipe alloy = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeFluid(Fixtures.fluid("test:a"), 100, 0, 1),
                        Fixtures.consumeFluid(Fixtures.fluid("test:b"), 100, 0, 1)),
                List.of(Fixtures.fluidOutput(Fixtures.fluid("test:alloy"), 200, 0, OutputRole.PRIMARY)), 20,
                Fixtures.allowedConditions("tinkers.smeltery", true, false),
                Fixtures.tinkersFuel(Fixtures.fluid("minecraft:lava")));
        OtherRecipeReadResult limitedPerSource = Fixtures.read(Fixtures.snapshot(List.of(tinkersRaw(), alloy)), perSource);
        assertTrue(limitedPerSource.catalog().recipes().isEmpty());
        OtherScanIssue perIssue = limitedPerSource.issues().get(0);
        assertEquals("tinkers.smeltery", perIssue.sourceId());
        assertEquals(PlanSeverity.ERROR, perIssue.severity());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded", perIssue.messageKey());
        assertEquals(2, perIssue.args().get("count"));
        assertEquals(1, perIssue.args().get("limit"));
        assertEquals(PlanSeverity.ERROR, Fixtures.diagnostic(limitedPerSource, "tinkers.smeltery", "limit_exceeded").severity());
        // Total limit stops at sourceId order boundary (tinkers.smeltery < water.fill).
        OtherReadLimits total = new OtherReadLimits(2000, 1, 64, 16, 64);
        OtherRecipeReadResult limitedTotal = Fixtures.read(Fixtures.snapshot(List.of(tinkersRaw(), waterRaw())), total);
        assertEquals(1, limitedTotal.catalog().recipes().size());
        assertEquals("tinkers.smeltery", limitedTotal.catalog().recipes().get(0).sourceId());
        assertEquals(1, limitedTotal.layouts().all().size());
        assertEquals(1, limitedTotal.issues().size());
        OtherScanIssue totalIssue = limitedTotal.issues().get(0);
        assertEquals("water.fill", totalIssue.sourceId());
        assertEquals(PlanSeverity.ERROR, totalIssue.severity());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded", totalIssue.messageKey());
        assertEquals(2, totalIssue.args().get("count"));
        assertEquals(1, totalIssue.args().get("limit"));
        // maxInputs.
        OtherRawRecipe twoInputs = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(Fixtures.item("test:a"), 1, 0, 1),
                        Fixtures.consumeItem(Fixtures.item("test:b"), 1, 0, 1)),
                List.of(Fixtures.fluidOutput(Fixtures.fluid("test:out"), 100, 0, OutputRole.PRIMARY)), 20,
                Fixtures.allowedConditions("tinkers.smeltery", true, false),
                Fixtures.tinkersFuel(Fixtures.fluid("minecraft:lava")));
        OtherRecipeReadResult limitedInputs = Fixtures.read(Fixtures.snapshot(List.of(twoInputs)),
                new OtherReadLimits(2000, 20_000, 64, 1, 64));
        assertTrue(limitedInputs.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded", limitedInputs.issues().get(0).messageKey());
        assertEquals(2, limitedInputs.issues().get(0).args().get("count"));
        assertEquals(1, limitedInputs.issues().get(0).args().get("limit"));
        // maxAlternatives.
        OtherRawRecipe twoAlts = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItems(List.of(Fixtures.item("test:a"), Fixtures.item("test:b")), 1, 0, 1)),
                List.of(Fixtures.fluidOutput(Fixtures.fluid("test:out"), 100, 0, OutputRole.PRIMARY)), 20,
                Fixtures.allowedConditions("tinkers.smeltery", true, false),
                Fixtures.tinkersFuel(Fixtures.fluid("minecraft:lava")));
        OtherRecipeReadResult limitedAlts = Fixtures.read(Fixtures.snapshot(List.of(twoAlts)),
                new OtherReadLimits(2000, 20_000, 64, 16, 1));
        assertTrue(limitedAlts.catalog().recipes().isEmpty());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded", limitedAlts.issues().get(0).messageKey());
        assertEquals(2, limitedAlts.issues().get(0).args().get("count"));
        // maxIssues caps both issue export and combined diagnostics with explicit limit_exceeded.
        OtherRecipeReadResult limitedIssues = Fixtures.read(Fixtures.snapshot(List.of(),
                Fixtures.allAvailableStatuses()), new OtherReadLimits(2000, 20_000, 1, 16, 64));
        assertTrue(limitedIssues.issues().isEmpty());
        assertEquals(1, limitedIssues.catalog().diagnostics().size());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded",
                limitedIssues.catalog().diagnostics().get(0).messageKey());
        assertEquals(PlanSeverity.ERROR, limitedIssues.catalog().diagnostics().get(0).severity());
        assertEquals(1, limitedIssues.catalog().diagnostics().get(0).args().get("limit"));
        OtherRecipeReadResult limitedIssueCount = Fixtures.read(Fixtures.snapshot(List.of(),
                Fixtures.allAvailableStatuses(), List.of(
                        issue(PlanSeverity.WARN, "unverified", "tinkers.smeltery", Map.of("sample", "a")),
                        issue(PlanSeverity.WARN, "unverified", "nasa.workbench", Map.of("sample", "b")))),
                new OtherReadLimits(2000, 20_000, 1, 16, 64));
        assertEquals(1, limitedIssueCount.issues().size());
        assertEquals("rts.automation.recipe.other.diag.limit_exceeded", limitedIssueCount.issues().get(0).messageKey());
        assertEquals(1, limitedIssueCount.catalog().diagnostics().size());
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(0, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(1, 0, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(1, 1, 0, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(1, 1, 1, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(1, 1, 1, 1, 0));
    }

    @Test
    void invalidRawRecipesAreIsolatedAndAggregatedBySourceReason() {
        ItemKey in = Fixtures.item("test:in");
        ItemKey out = Fixtures.item("test:out");
        FluidKey lava = Fixtures.fluid("minecraft:lava");
        RecipeConditions tinkersCond = Fixtures.allowedConditions("tinkers.smeltery", true, false);
        FuelSpec fuel = Fixtures.tinkersFuel(lava);
        OtherRawRecipe valid = tinkersRaw();
        OtherRawRecipe noInput = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(), List.of(Fixtures.itemOutput(out, 1, 0, OutputRole.PRIMARY)), 20, tinkersCond, fuel);
        OtherRawRecipe badChance1 = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(in, 1, 10_001, 1)),
                List.of(Fixtures.itemOutput(out, 1, 0, OutputRole.PRIMARY)), 20, tinkersCond, fuel);
        OtherRawRecipe badChance2 = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(in, 1, -1, 1)),
                List.of(Fixtures.itemOutput(out, 1, 0, OutputRole.PRIMARY)), 20, tinkersCond, fuel);
        OtherRawRecipe badOutput = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeItem(in, 1, 0, 1)),
                List.of(new OtherRawOutput(in, lava, 1, 0, OutputRole.PRIMARY)), 20, tinkersCond, fuel);
        OtherRawRecipe missingDuration = Fixtures.raw("gt.cokeoven", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(in, 1, 0, 0)),
                List.of(Fixtures.itemOutput(out, 1, 0, OutputRole.PRIMARY)), 0,
                Fixtures.allowedConditions("gt.cokeoven", true, false), null);
        OtherRawRecipe unknownSource = Fixtures.raw("mystery.mod", "mystery", RecipeKind.MACHINE,
                List.of(Fixtures.consumeItem(in, 1, 0, 0)),
                List.of(Fixtures.itemOutput(out, 1, 0, OutputRole.PRIMARY)), 10, Fixtures.baseConditions(), null,
                Set.of(), Map.of(), OtherRawRecipe.VERIFIED);
        OtherRecipeSnapshot snapshot = Fixtures.snapshot(List.of(valid, noInput, badChance1, badChance2,
                badOutput, missingDuration, unknownSource));
        OtherRecipeReadResult result = Fixtures.read(snapshot);
        assertEquals(1, result.catalog().recipes().size());
        assertEquals("tinkers.smeltery", result.catalog().recipes().get(0).sourceId());
        Map<String, OtherScanIssue> issues = new LinkedHashMap<>();
        for (OtherScanIssue issue : result.issues()) issues.put(issue.sourceId() + "|" + issue.messageKey(), issue);
        assertEquals(5, result.issues().size());
        OtherScanIssue chance = issues.get("tinkers.smeltery|rts.automation.recipe.other.diag.invalid_chance");
        assertEquals(2, chance.args().get("count"));
        assertEquals("tinkers.smeltery#2,tinkers.smeltery#3", chance.args().get("sample"));
        assertEquals(1, issues.get("tinkers.smeltery|rts.automation.recipe.other.diag.no_input").args().get("count"));
        assertEquals("tinkers.smeltery#1",
                issues.get("tinkers.smeltery|rts.automation.recipe.other.diag.no_input").args().get("sample"));
        assertEquals(1, issues.get("tinkers.smeltery|rts.automation.recipe.other.diag.invalid_output").args().get("count"));
        OtherScanIssue duration = issues.get("gt.cokeoven|rts.automation.recipe.other.diag.missing_duration");
        assertEquals(PlanSeverity.WARN, duration.severity());
        OtherScanIssue unknown = issues.get("mystery.mod|rts.automation.recipe.other.diag.source_unavailable");
        assertEquals(PlanSeverity.ERROR, unknown.severity());
        assertEquals(4, result.issues().stream().filter(i -> i.sourceId().equals("tinkers.smeltery")).count() + 1);
        for (OtherScanIssue issue : result.issues()) {
            PlanDiagnostic diagnostic = result.catalog().diagnostics().stream()
                    .filter(d -> d.nodeKey().equals(issue.sourceId()) && d.messageKey().equals(issue.messageKey()))
                    .findFirst().orElseThrow();
            assertEquals("RTS-PLAN-002", diagnostic.code());
            assertEquals(-1, diagnostic.stageIndex());
            assertEquals(issue.severity(), diagnostic.severity());
        }
    }

    @Test
    void duplicateRowsMergeLayoutsAndReorderedEquivalentInputsAreDeterministic() {
        OtherRecipeSnapshot duplicate = Fixtures.snapshot(List.of(tinkersRaw(), tinkersRaw()));
        OtherRecipeReadResult dup = Fixtures.read(duplicate);
        assertEquals(1, dup.catalog().recipes().size());
        assertEquals(1, dup.layouts().all().size());
        assertTrue(dup.issues().isEmpty());
        Fixtures.assertNoWarnOrError(dup);
        OtherRawRecipe alloy = Fixtures.raw("tinkers.smeltery", RecipeKind.SMELTERY,
                List.of(Fixtures.consumeFluid(Fixtures.fluid("test:a"), 100, 0, 1),
                        Fixtures.consumeFluid(Fixtures.fluid("test:b"), 100, 0, 1)),
                List.of(Fixtures.fluidOutput(Fixtures.fluid("test:alloy"), 200, 0, OutputRole.PRIMARY)), 20,
                Fixtures.allowedConditions("tinkers.smeltery", true, false), Fixtures.tinkersFuel(Fixtures.fluid("minecraft:lava")));
        OtherRecipeSnapshot forward = Fixtures.snapshot(List.of(tinkersRaw(), alloy));
        OtherRecipeSnapshot reverse = Fixtures.snapshot(List.of(alloy, tinkersRaw()));
        OtherRecipeReadResult first = Fixtures.read(forward);
        OtherRecipeReadResult second = Fixtures.read(reverse);
        assertEquals(first, second);
        assertEquals(2, first.catalog().recipes().size());
        assertEquals(2, first.layouts().all().size());
        assertTrue(first.issues().isEmpty());
        Fixtures.assertNoWarnOrError(first);
    }

    @Test
    void readSourceFiltersCatalogAndLimitationsWhileReadsRescanWithoutCache() {
        AtomicReference<OtherRecipeSnapshot> current = new AtomicReference<>(Fixtures.snapshot(List.of(tinkersRaw())));
        int[] scans = {0};
        OtherRecipeReader reader = new OtherRecipeReader(ctx -> {
            scans[0]++;
            return current.get();
        });
        OtherReadContext ctx = Fixtures.ctx("rescan");
        List<RecipeSource> sources = reader.sources(ctx);
        assertEquals(1, scans[0]);
        assertEquals(8, sources.size());
        assertTrue(sources.stream().allMatch(RecipeSource::available));
        assertTrue(sources.stream().allMatch(s -> s.revision() == 7L));
        assertTrue(sources.stream().allMatch(s -> s.sourceId().startsWith("gt.") == false || s.available()));
        RecipeCatalog tinkersCatalog = sources.get(0).read();
        assertEquals(2, scans[0]);
        assertEquals(1, tinkersCatalog.recipes().size());
        assertEquals("tinkers.smeltery", tinkersCatalog.recipes().get(0).sourceId());
        assertTrue(tinkersCatalog.diagnostics().stream().allMatch(d -> d.severity() == PlanSeverity.INFO));
        assertEquals(3, Fixtures.diagnostic(new OtherRecipeReadResult(tinkersCatalog, OtherRecipeLayoutIndex.empty(),
                OtherRecipeLimitations.all(), List.of(), List.of()), "tinkers.smeltery", "limitations").args().get("count"));
        RecipeCatalog waterSource = sources.get(7).read();
        assertEquals(3, scans[0]);
        assertTrue(waterSource.recipes().isEmpty());
        OtherRecipeReadResult all = reader.readAll(ctx);
        assertEquals(4, scans[0]);
        assertEquals(1, all.catalog().recipes().size());
        assertEquals(8, all.statuses().size());
        assertEquals(8, all.catalog().diagnostics().stream()
                .filter(d -> d.messageKey().endsWith(".limitations")).count());
        assertEquals(1, reader.readSource("tinkers.smeltery", ctx).catalog().recipes().size());
        assertEquals(5, scans[0]);
        current.set(Fixtures.snapshot(List.of(waterRaw())));
        OtherRecipeReadResult changed = reader.readAll(ctx);
        assertEquals(6, scans[0]);
        assertEquals(1, changed.catalog().recipes().size());
        assertEquals("water.fill", changed.catalog().recipes().get(0).sourceId());
        assertNotEquals(all.catalog().recipes().get(0).id(), changed.catalog().recipes().get(0).id());
        assertEquals("water.fill", sources.get(7).read().recipes().get(0).sourceId());
        assertEquals(7, scans[0]);
        assertThrows(IllegalArgumentException.class, () -> reader.readSource("unknown", ctx));
        assertThrows(IllegalArgumentException.class, () -> reader.readSource(null, ctx));
        assertThrows(IllegalArgumentException.class, () -> reader.readAll(null));
        assertThrows(IllegalArgumentException.class, () -> reader.readSource("tinkers.smeltery", null));
        assertThrows(IllegalArgumentException.class, () -> new OtherRecipeReader(null));
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeMapper.map(null, Fixtures.snapshot(List.of())));
        assertThrows(IllegalArgumentException.class, () -> OtherRecipeMapper.map(ctx, null));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadLimits(0, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadContext("", 0, 0,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), OtherReadLimits.standard()));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadContext("x", -1, 0,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), OtherReadLimits.standard()));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadContext("x", 0, -1,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), OtherReadLimits.standard()));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadContext("x", 0, 0,
                null, OtherReadLimits.standard()));
        assertThrows(IllegalArgumentException.class, () -> new OtherReadContext("x", 0, 0,
                com.gtnhrts.rts.autocore.recipe.model.RecipeModelLimits.standard(), null));
    }

    @Test
    void realOptionalModScannerSmokeFailsClosedWithoutThrowing() {
        OtherRecipeSnapshot snapshot = new McOtherRecipeScanner().scan(Fixtures.ctx("real-other-smoke"));
        assertNotNull(snapshot);
        assertEquals(42L, snapshot.observedAtTick());
        assertEquals(8, snapshot.statuses().size());
        assertEquals(new HashSet<>(OtherSourceTable.sourceIds()),
                snapshot.statuses().stream().map(OtherSourceStatus::sourceId).collect(java.util.stream.Collectors.toSet()));
        OtherRecipeReadResult result = Fixtures.read(snapshot);
        assertNotNull(result.catalog());
        assertEquals(8, result.statuses().size());
        assertEquals(13, result.limitations().size());
        assertTrue(result.catalog().diagnostics().stream().allMatch(d ->
                d.code().equals("RTS-PLAN-002") && d.stageIndex() == -1));
        assertTrue(result.catalog().diagnostics().size() <= OtherReadLimits.standard().maxIssues());
        assertTrue(result.issues().size() <= OtherReadLimits.standard().maxIssues());
        for (OtherSourceStatus status : result.statuses()) {
            if (!status.available()) assertFalse(status.reason().isBlank());
        }
    }
}
