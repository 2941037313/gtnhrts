package com.gtnhrts.rts.step1.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCodes;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCommands;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanPreview;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanSession;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** W4 command-level preview tests; real mapper/index over fixture facts, no MC registry access. */
final class RecipePreviewCommandTest {

    private static Map<String, String> data(CommandResult result) {
        return result.data();
    }

    @Test
    void readyPreviewReturnsRealMaterialsPlanAndSmallData() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        CommandResult result = h.previewReady();
        assertTrue(result.accepted(), result.code() + " " + result.messageKey());
        assertEquals("", result.code());
        assertEquals(7L, result.revision());
        Map<String, String> data = data(result);
        assertEquals(h.furnaceId.canonical(), data.get("recipeKey"));
        assertEquals("1", data.get("quantity"));
        assertEquals("1", data.get("goalAmount"));
        assertEquals("READY", data.get("status"));
        assertEquals("true", data.get("ready"));
        assertEquals("true", data.get("canSubmit"));
        assertEquals("false", data.get("stale"));
        assertEquals("7", data.get("revision"));
        assertEquals("none", data.get("shortage"));
        assertEquals("ready", data.get("cause"));
        assertEquals("", data.get("code"));
        assertTrue(data.get("planId").startsWith("plan-"));

        RecipePlanPreview preview = h.session().findPreview(new PlanId(data.get("planId"))).orElseThrow();
        assertEquals(h.furnaceId, preview.recipeId());
        assertEquals(PlanFixtures.FURNACE, preview.outputKey());
        assertEquals(1, preview.outputPerCraft());
        assertEquals(1, preview.goalAmount());
        assertEquals(1L, preview.generation());
        assertEquals(7L, preview.worldRevision());
        assertEquals(1L, preview.catalogRevision());
        assertEquals(100L, preview.capturedAtTick());
        assertEquals(PlanFixtures.TABLE_ID, preview.stationId());
        assertEquals(PlanFixtures.CHEST_ID, preview.storageId());
        assertTrue(preview.diagnostics().isEmpty());
        assertEquals(1, preview.materials().size());
        RecipePlanPreview.MaterialLine line = preview.materials().get(0);
        assertEquals(PlanFixtures.COBBLE, line.resource());
        assertEquals(8, line.required());
        assertEquals(8, line.available());
        assertFalse(line.shortage());

        // The stock snapshot excludes the goal item, so "craft one more" still needs a stage.
        h.stock.with(PlanFixtures.FURNACE, 1);
        CommandResult again = h.previewReady();
        assertTrue(again.accepted());
        assertEquals("READY", data(again).get("status"));
        RecipePlanPreview next = h.session().findPreview(new PlanId(data(again).get("planId"))).orElseThrow();
        assertEquals(1, next.materials().size(), "goal item must not be consumed as a material");
        assertEquals(PlanFixtures.COBBLE, next.materials().get(0).resource());
    }

    @Test
    void shortagePreviewReportsExactRequiredAndAvailableCounts() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stock.replace(PlanFixtures.COBBLE, 2);
        CommandResult result = h.previewReady();
        assertTrue(result.accepted(), "a computed non-ready plan is still a completed preview");
        Map<String, String> data = data(result);
        assertEquals("NO_SOLUTION", data.get("status"));
        assertEquals("false", data.get("ready"));
        assertEquals("false", data.get("canSubmit"));
        assertEquals("material_shortage", data.get("cause"));
        assertEquals("RTS-PLAN-007", data.get("code"));
        assertEquals("minecraft:cobblestone@0 2/8", data.get("shortage"));
        RecipePlanPreview preview = h.session().findPreview(new PlanId(data.get("planId"))).orElseThrow();
        assertEquals(1, preview.materials().size());
        RecipePlanPreview.MaterialLine line = preview.materials().get(0);
        assertEquals(PlanFixtures.COBBLE, line.resource());
        assertEquals(8, line.required());
        assertEquals(2, line.available());
        assertTrue(line.shortage());
    }

    @Test
    void quantityIsCraftCountAndScalesRequiredMaterials() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stock.replace(PlanFixtures.COBBLE, 16);
        CommandResult ready = h.preview(Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "2"),
                Map.of("dryRun", "true"));
        assertTrue(ready.accepted(), ready.code());
        assertEquals("2", ready.data().get("quantity"));
        assertEquals("2", ready.data().get("goalAmount"));
        assertEquals("READY", ready.data().get("status"));
        RecipePlanPreview preview = h.session().findPreview(new PlanId(ready.data().get("planId"))).orElseThrow();
        assertEquals(16, preview.materials().get(0).required());
        assertEquals(16, preview.materials().get(0).available());

        h.stock.replace(PlanFixtures.COBBLE, 8);
        CommandResult shortResult = h.preview(Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "2"),
                Map.of("dryRun", "true"));
        assertEquals("NO_SOLUTION", shortResult.data().get("status"));
        assertEquals("RTS-PLAN-007", shortResult.data().get("code"));
        assertEquals("minecraft:cobblestone@0 8/16", shortResult.data().get("shortage"));
        RecipePlanPreview shortPreview = h.session()
                .findPreview(new PlanId(shortResult.data().get("planId"))).orElseThrow();
        assertEquals(16, shortPreview.materials().get(0).required());
        assertEquals(8, shortPreview.materials().get(0).available());
    }

    @Test
    void missingCraftingTableIsNoStationNotMaterialShortage() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stations.snapshot = PlanFixtures.stationSnapshot(7L, 100L, List.of(),
                PlanFixtures.defaultStorage(7L), true, List.of());
        CommandResult result = h.previewReady();
        assertTrue(result.accepted());
        assertEquals("NO_SOLUTION", result.data().get("status"));
        assertEquals("no_station", result.data().get("cause"));
        assertEquals("RTS-PLAN-004", result.data().get("code"));
        assertEquals("false", result.data().get("canSubmit"));
        assertEquals("none", result.data().get("shortage"));
        RecipePlanPreview preview = h.session()
                .findPreview(new PlanId(result.data().get("planId"))).orElseThrow();
        // Stock is complete, so the material is shown as available; only the station is missing.
        assertEquals(1, preview.materials().size());
        assertEquals(PlanFixtures.COBBLE, preview.materials().get(0).resource());
        assertEquals(8, preview.materials().get(0).available());
        assertFalse(preview.materials().get(0).shortage());
    }

    @Test
    void partialOrUnavailableStationScanIsUnknownWorldNotNoStation() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stations.available = false;
        h.stations.snapshot = PlanFixtures.stationSnapshot(7L, 100L, List.of(),
                PlanFixtures.defaultStorage(7L), false, List.of("RTS-WORLD-002"));
        CommandResult result = h.previewReady();
        assertTrue(result.accepted());
        assertEquals("UNSUPPORTED", result.data().get("status"));
        assertEquals("unknown_world", result.data().get("cause"));
        assertEquals("RTS-PLAN-001", result.data().get("code"));
        assertEquals("rts.automation.step1.plan.preview_unknown_world", result.messageKey());
        RecipePlanPreview preview = h.session()
                .findPreview(new PlanId(result.data().get("planId"))).orElseThrow();
        assertTrue(preview.materials().isEmpty(), "unknown stock/world must not fabricate counts");
        assertEquals("none", preview.shortageCompact());
    }

    @Test
    void unknownStockIsNeverTreatedAsZero() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stock.known = false;
        h.stock.stock.clear();
        h.stock.unknownReason = "rts.step1.stock.not_checked";
        CommandResult result = h.previewReady();
        assertTrue(result.accepted());
        assertEquals("UNSUPPORTED", result.data().get("status"));
        assertEquals("false", result.data().get("ready"));
        assertEquals("false", result.data().get("canSubmit"));
        assertEquals("unknown_stock", result.data().get("cause"));
        assertEquals("RTS-PLAN-001", result.data().get("code"));
        assertEquals("rts.automation.step1.plan.preview_unknown_stock", result.messageKey());
        assertEquals("none", result.data().get("shortage"));
        RecipePlanPreview preview = h.session()
                .findPreview(new PlanId(result.data().get("planId"))).orElseThrow();
        assertTrue(preview.materials().isEmpty());
        assertEquals(0L, preview.fingerprint().stockKnown() ? 1L : 0L);
    }

    @Test
    void previewWhoseLiveRevisionMovesBecomesStaleAndCannotSubmit() {
        AtomicLong revisionCalls = new AtomicLong();
        PlanFixtures.FakeStock stock = new PlanFixtures.FakeStock();
        stock.replace(PlanFixtures.COBBLE, 8);
        PlanFixtures.FakeStations stations = new PlanFixtures.FakeStations();
        stations.snapshot = PlanFixtures.defaultStations(7L, 100L);
        RecipePlanSession session = new RecipePlanSession("world:test", () -> 1L,
                () -> revisionCalls.getAndIncrement() == 0L ? 7L : 8L, () -> 100L,
                new PlanFixtures.FakeClock(), stations, stock, new PlanFixtures.FakeIntake(),
                ctx -> PlanFixtures.furnaceSnapshot(), null, null, 200);
        RecipePlanCommands commands = new RecipePlanCommands(() -> session);
        RecipeId id = PlanFixtures.furnaceRecipeId(session.recipeIndex());
        CommandResult result = commands.execute(
                new com.gtnhrts.rts.api.core.CommandContext(
                        com.gtnhrts.rts.api.core.CommandId.of(new java.util.UUID(0, 1)),
                        com.gtnhrts.rts.api.core.CommandOrigin.PLAYER_UI, "ui", 100L,
                        Map.of("dryRun", "true")),
                new com.gtnhrts.rts.api.core.RtsCommand(
                        com.gtnhrts.rts.api.core.CommandId.of(new java.util.UUID(0, 1)),
                        "recipe.preview", Map.of("recipeKey", id.canonical()),
                        com.gtnhrts.rts.api.core.CommandOrigin.PLAYER_UI, "ui"));
        assertTrue(result.accepted(), "a computed stale plan is reported, not dropped as invalid");
        assertEquals("STALE", result.data().get("status"));
        assertEquals("true", result.data().get("stale"));
        assertEquals("false", result.data().get("ready"));
        assertEquals("false", result.data().get("canSubmit"));
        assertEquals("stale", result.data().get("cause"));
        assertEquals("RTS-PLAN-018", result.data().get("code"));
        RecipePlanPreview preview = session.findPreview(new PlanId(result.data().get("planId"))).orElseThrow();
        assertTrue(preview.stale());
        assertFalse(preview.canSubmit());
    }

    @Test
    void unknownRecipeAndStrictArgumentsAreRejected() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        CommandResult unknown = h.preview(Map.of("recipeKey", "vanilla:crafting/shaped/3x3/0000000000000000"),
                Map.of("dryRun", "true"));
        assertFalse(unknown.accepted());
        assertEquals("RTS-PLAN-003", unknown.code());
        assertEquals("rts.automation.step1.plan.unknown_recipe", unknown.messageKey());
        assertEquals("RTS-PLAN-003", unknown.data().get("code"));

        for (Map<String, String> bad : List.of(
                Map.<String, String>of(),
                Map.of("recipeKey", h.furnaceId.canonical(), "planId", "x"),
                Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "0"),
                Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "65"),
                Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "01"),
                Map.of("recipeKey", h.furnaceId.canonical(), "quantity", "abc"),
                Map.of("recipeKey", "not-a-recipe"))) {
            CommandResult rejected = h.preview(bad, Map.of("dryRun", "true"));
            assertFalse(rejected.accepted(), bad.toString());
            assertEquals("RTS-CORE-013", rejected.code(), bad.toString());
        }
        CommandResult notDry = h.preview(Map.of("recipeKey", h.furnaceId.canonical()),
                Map.of("dryRun", "false"));
        assertFalse(notDry.accepted());
        assertEquals("RTS-CORE-013", notDry.code());
    }
}
