package com.gtnhrts.rts.step1.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandContext;
import com.gtnhrts.rts.api.core.CommandId;
import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.core.CommandResult;
import com.gtnhrts.rts.api.core.RtsCommand;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.automation.recipe.vanilla.VanillaRecipeSnapshot;
import com.gtnhrts.rts.automation.step1.contract.Step1OrderIntake;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCodes;
import com.gtnhrts.rts.automation.step1.plan.RecipePlanCommands;
import com.gtnhrts.rts.core.command.CommandBusImpl;
import com.gtnhrts.rts.core.command.CommandLog;
import com.gtnhrts.rts.core.command.CommandRegistryImpl;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** W4 command-level order tests: freshness, confirmation, idempotency, world switch, no session. */
final class RecipeOrderCommandTest {

    private static CommandResult previewReady(PlanFixtures.Harness h) {
        CommandResult preview = h.previewReady();
        assertTrue(preview.accepted(), preview.code() + " " + preview.messageKey());
        assertEquals("READY", preview.data().get("status"));
        return preview;
    }

    @Test
    void orderAcceptsReadyPreviewOnceThroughIntake() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        CommandResult order = h.order(planId, "quantity", "1");
        assertTrue(order.accepted(), order.code() + " " + order.messageKey());
        assertEquals("rts.automation.step1.plan.order_accepted", order.messageKey());
        assertEquals(planId, order.data().get("planId"));
        assertEquals("task-1", order.data().get("taskId"));
        assertEquals("task-1", order.data().get("orderId"));
        assertEquals("1", order.data().get("quantity"));
        assertEquals("READY", order.data().get("status"));
        assertEquals("false", order.data().get("idempotent"));
        String acceptedPlanId = order.data().get("acceptedPlanId");
        assertNotNull(acceptedPlanId);
        assertNotEquals(planId, acceptedPlanId, "submit recomputes a fresh accepted plan id");
        assertEquals(7L, order.revision());
        assertEquals(1, h.intake.acceptCalls.get());
        assertEquals(1, h.intake.created.get());
        Step1OrderIntake.Request request = h.intake.requests.get(0);
        assertEquals(new PlanId(planId), request.planId());
        assertEquals(planId, request.idempotencyKey());
        assertEquals(h.furnaceId, request.recipeId());
        assertEquals(PlanFixtures.FURNACE.canonical(), request.goalKey());
        assertEquals(1, request.quantity());
        assertEquals(PlanFixtures.TABLE_ID, request.stationId());
        assertEquals(PlanFixtures.CHEST_ID, request.storageId());
        assertEquals("PLAYER_UI", request.origin());
        assertTrue(h.session().findOrder(new PlanId(planId)).isPresent());
    }

    @Test
    void samePlanIdIsIdempotentAndConflictingPayloadIsRejected() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        CommandResult first = h.order(planId);
        assertTrue(first.accepted());
        CommandResult replay = h.order(planId);
        assertTrue(replay.accepted(), replay.code());
        assertEquals("true", replay.data().get("idempotent"));
        assertEquals(first.data().get("taskId"), replay.data().get("taskId"));
        assertEquals(first.data().get("acceptedPlanId"), replay.data().get("acceptedPlanId"));
        assertEquals(1, h.intake.acceptCalls.get(), "same plan id must not create a second order");
        assertEquals(1, h.intake.created.get());

        CommandResult quantityConflict = h.order(planId, "quantity", "2");
        assertFalse(quantityConflict.accepted());
        assertEquals("RTS-CORE-014", quantityConflict.code());
        assertEquals("rts.automation.step1.plan.order_conflict", quantityConflict.messageKey());
        assertEquals(1, h.intake.acceptCalls.get());
    }

    @Test
    void stockContentChangeRejectsAndInvalidatesPreviewWithoutReplanning() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        h.stock.replace(PlanFixtures.COBBLE, 7);
        CommandResult stale = h.order(planId);
        assertFalse(stale.accepted());
        assertEquals("RTS-PLAN-018", stale.code());
        assertEquals("rts.automation.step1.plan.preview_stale", stale.messageKey());
        assertEquals("stock", stale.data().get("staleReason"));
        assertEquals("true", stale.data().get("stale"));
        assertEquals("false", stale.data().get("canSubmit"));
        assertEquals(0, h.intake.acceptCalls.get());
        assertTrue(h.session().findPreview(new PlanId(planId)).orElseThrow().stale());
        assertTrue(h.session().findOrder(new PlanId(planId)).isEmpty());

        // Restoring the old content does not resurrect the preview: a new preview is required.
        h.stock.replace(PlanFixtures.COBBLE, 8);
        CommandResult retry = h.order(planId);
        assertFalse(retry.accepted());
        assertEquals("RTS-PLAN-018", retry.code());
        assertEquals("preview_stale", retry.data().get("staleReason"));
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void noOpStockRecheckWithSameContentStaysOrderable() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        h.stock.revision += 5; // same confirmed content, only the read counter moved
        h.stock.replace(PlanFixtures.COBBLE, 8);
        CommandResult order = h.order(planId);
        assertTrue(order.accepted(), order.code() + " " + order.messageKey());
        assertEquals(1, h.intake.acceptCalls.get());
    }

    @Test
    void worldRevisionStationAndCatalogChangesEachRejectAsStale() {
        // world revision moved
        PlanFixtures.Harness revisionMoved = new PlanFixtures.Harness();
        String planA = PlanFixtures.Harness.planId(previewReady(revisionMoved));
        revisionMoved.revision.set(8L);
        revisionMoved.refreshStations();
        CommandResult staleA = revisionMoved.order(planA);
        assertFalse(staleA.accepted());
        assertEquals("RTS-PLAN-018", staleA.code());
        assertEquals("worldRevision", staleA.data().get("staleReason"));
        assertEquals(0, revisionMoved.intake.acceptCalls.get());

        // crafting table removed / moved
        PlanFixtures.Harness tableMoved = new PlanFixtures.Harness();
        String planB = PlanFixtures.Harness.planId(previewReady(tableMoved));
        tableMoved.stations.snapshot = PlanFixtures.stationSnapshot(7L, 100L, List.of(),
                PlanFixtures.defaultStorage(7L), true, List.of());
        CommandResult staleB = tableMoved.order(planB);
        assertFalse(staleB.accepted());
        assertEquals("RTS-PLAN-018", staleB.code());
        assertEquals("stations", staleB.data().get("staleReason"));
        assertEquals(0, tableMoved.intake.acceptCalls.get());

        // catalog scan refreshed (catalog revision advanced)
        PlanFixtures.Harness catalogChanged = new PlanFixtures.Harness();
        String planC = PlanFixtures.Harness.planId(previewReady(catalogChanged));
        catalogChanged.session().refreshRecipes(101L);
        CommandResult staleC = catalogChanged.order(planC);
        assertFalse(staleC.accepted());
        assertEquals("RTS-PLAN-018", staleC.code());
        assertEquals("catalogRevision", staleC.data().get("staleReason"));
        assertEquals(0, catalogChanged.intake.acceptCalls.get());
    }

    @Test
    void previewOlderThanMaxAgeIsStaleEvenWhenFactsMatch() {
        PlanFixtures.Harness h = new PlanFixtures.Harness(true, 10);
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        h.tick.set(111L);
        CommandResult stale = h.order(planId);
        assertFalse(stale.accepted());
        assertEquals("RTS-PLAN-018", stale.code());
        assertEquals("age", stale.data().get("staleReason"));
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void notReadyPreviewIsRejectedWithItsPlanCode() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        h.stock.replace(PlanFixtures.COBBLE, 2);
        CommandResult preview = h.previewReady();
        assertEquals("NO_SOLUTION", preview.data().get("status"));
        String planId = PlanFixtures.Harness.planId(preview);
        CommandResult order = h.order(planId);
        assertFalse(order.accepted());
        assertEquals("RTS-PLAN-007", order.code());
        assertEquals("rts.automation.step1.plan.preview_not_ready_order", order.messageKey());
        assertEquals("NO_SOLUTION", order.data().get("status"));
        assertEquals("false", order.data().get("ready"));
        assertEquals("false", order.data().get("stale"));
        assertEquals("material_shortage", order.data().get("cause"));
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void missingIntakeRejectsOrderAndPreviewIsNotSubmittable() {
        PlanFixtures.Harness h = new PlanFixtures.Harness(false, 200);
        CommandResult preview = previewReady(h);
        assertEquals("false", preview.data().get("canSubmit"));
        assertEquals("intake_unavailable", preview.data().get("cause"));
        assertEquals("rts.automation.step1.plan.intake_unavailable", preview.messageKey());
        String planId = PlanFixtures.Harness.planId(preview);
        CommandResult order = h.order(planId);
        assertFalse(order.accepted());
        assertEquals("RTS-CMD-002", order.code());
        assertEquals("rts.automation.step1.plan.intake_unavailable", order.messageKey());
        assertTrue(order.data().get("stale").equals("false"));
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void confirmationTokenOriginAndDryRunAreEnforcedBeforeAnyOrder() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));

        CommandResult noToken = h.order(planId, Map.of(), Map.of(), CommandOrigin.PLAYER_UI);
        assertFalse(noToken.accepted());
        assertEquals("RTS-CORE-013", noToken.code());
        assertEquals("rts.automation.step1.plan.confirm_required", noToken.messageKey());

        CommandResult dryRun = h.order(planId, Map.of(),
                Map.of("confirmToken", "token-1", "dryRun", "true"), CommandOrigin.PLAYER_UI);
        assertFalse(dryRun.accepted());
        assertEquals("RTS-CORE-013", dryRun.code());

        CommandResult chat = h.order(planId, Map.of(), Map.of("confirmToken", "token-1"),
                CommandOrigin.CHAT);
        assertFalse(chat.accepted());
        assertEquals("RTS-CORE-013", chat.code());

        CommandResult hotkey = h.order(planId, Map.of(), Map.of("confirmToken", "token-1"),
                CommandOrigin.HOTKEY);
        assertFalse(hotkey.accepted());
        assertEquals("RTS-CORE-013", hotkey.code());
        assertEquals(0, h.intake.acceptCalls.get());
        assertFalse(h.session().findPreview(new PlanId(planId)).orElseThrow().stale(),
                "rejected confirmation attempts must not consume the preview");

        CommandResult valid = h.order(planId);
        assertTrue(valid.accepted(), valid.code() + " " + valid.messageKey());
        assertEquals(1, h.intake.acceptCalls.get());
    }

    @Test
    void strictOrderArgumentsAreValidated() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        List<Map<String, String>> badArgs = List.of(
                Map.of("recipeKey", h.furnaceId.canonical()),
                Map.of("planId", planId),
                Map.of("planId", planId, "recipeKey", h.furnaceId.canonical(), "extra", "x"),
                Map.of("planId", planId, "recipeKey", h.furnaceId.canonical(), "quantity", "0"),
                Map.of("planId", planId, "recipeKey", h.furnaceId.canonical(), "quantity", "65"),
                Map.of("planId", " ", "recipeKey", h.furnaceId.canonical()),
                Map.of("planId", "id with space", "recipeKey", h.furnaceId.canonical()),
                Map.of("planId", planId, "recipeKey", "bad-recipe"));
        for (Map<String, String> args : badArgs) {
            CommandId id = h.newId();
            CommandResult rejected = h.commands.execute(
                    new CommandContext(id, CommandOrigin.PLAYER_UI, "ui", 100L,
                            Map.of("confirmToken", "token-1")),
                    new RtsCommand(id, RecipePlanCodes.COMMAND_ORDER, args, CommandOrigin.PLAYER_UI,
                            "ui"));
            assertFalse(rejected.accepted(), args.toString());
            assertEquals("RTS-CORE-013", rejected.code(), args.toString());
        }
        assertEquals(0, h.intake.acceptCalls.get());
    }

    @Test
    void intakeRejectionIsPropagatedAndDoesNotAllowSilentReplay() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        String planId = PlanFixtures.Harness.planId(previewReady(h));
        h.intake.forced = Step1OrderIntake.Result.rejected("RTS-CMD-002", "rts.step1.queue.recovering", 0L);
        CommandResult rejected = h.order(planId);
        assertFalse(rejected.accepted());
        assertEquals("RTS-CMD-002", rejected.code());
        assertEquals("rts.step1.queue.recovering", rejected.messageKey());
        assertEquals(1, h.intake.acceptCalls.get());
        assertTrue(h.session().findOrder(new PlanId(planId)).isEmpty());
        assertTrue(h.session().findPreview(new PlanId(planId)).orElseThrow().stale());

        h.intake.forced = null;
        CommandResult retry = h.order(planId);
        assertFalse(retry.accepted());
        assertEquals("RTS-PLAN-018", retry.code());
        assertEquals(1, h.intake.acceptCalls.get(), "consumed preview must not be submitted again");
    }

    @Test
    void duplicateRequestIdReturnsSameResultAndNeverCreatesSecondOrder() {
        PlanFixtures.Harness h = new PlanFixtures.Harness();
        CommandRegistryImpl registry = new CommandRegistryImpl(event -> { });
        assertEquals(2, new RecipePlanCommands(h.current::get).register(registry,
                new ModuleId("automation")));
        List<String> journal = new ArrayList<>();
        CommandLog log = new CommandLog() {
            @Override public void append(ScopeId scope, String line) {
                journal.add(line);
            }

            @Override public List<String> replay(ScopeId scope) {
                return List.copyOf(journal);
            }
        };
        MainThread main = new MainThread() {
            @Override public boolean isMainThread() {
                return true;
            }

            @Override public void execute(Runnable task) {
                task.run();
            }
        };
        Ticker ticker = () -> 100L;
        DiagnosticSink sink = event -> { };
        CommandBusImpl bus = new CommandBusImpl(ScopeId.solo("w4-test"), registry, log, sink, main,
                ticker, java.time.Clock.fixed(java.time.Instant.ofEpochMilli(1_000L),
                        java.time.ZoneOffset.UTC), "w4-session");
        CommandId previewId = h.newId();
        CommandResult preview = bus.execute(new RtsCommand(previewId,
                RecipePlanCodes.COMMAND_PREVIEW, Map.of("recipeKey", h.furnaceId.canonical()),
                CommandOrigin.PLAYER_UI, "ui"), Map.of("dryRun", "true"));
        assertTrue(preview.accepted(), preview.code() + " " + preview.messageKey());
        String planId = preview.data().get("planId");
        CommandId orderId = h.newId();
        RtsCommand order = new RtsCommand(orderId, RecipePlanCodes.COMMAND_ORDER,
                Map.of("planId", planId, "recipeKey", h.furnaceId.canonical()),
                CommandOrigin.PLAYER_UI, "ui");
        Map<String, String> attributes = Map.of("confirmToken", "token-1");
        CommandResult first = bus.execute(order, attributes);
        assertTrue(first.accepted(), first.code() + " " + first.messageKey());
        CommandResult replay = bus.execute(order, attributes);
        assertTrue(replay.accepted(), replay.code());
        assertEquals(first, replay, "the command bus must return the recorded first result");
        assertEquals(1, h.intake.acceptCalls.get());
        assertEquals(1, h.intake.created.get());

        // Same request id with a different payload is a command-level conflict, not a new order.
        RtsCommand conflicting = new RtsCommand(orderId, RecipePlanCodes.COMMAND_ORDER,
                Map.of("planId", planId, "recipeKey", h.furnaceId.canonical(), "quantity", "2"),
                CommandOrigin.PLAYER_UI, "ui");
        CommandResult conflict = bus.execute(conflicting, attributes);
        assertFalse(conflict.accepted());
        assertEquals("RTS-CORE-014", conflict.code());
        assertEquals(1, h.intake.acceptCalls.get());
    }

    @Test
    void worldSwitchAndClosedSessionCannotOrderAnOldPlan() {
        PlanFixtures.Harness oldWorld = new PlanFixtures.Harness();
        String oldPlan = PlanFixtures.Harness.planId(previewReady(oldWorld));
        PlanFixtures.Harness newWorld = new PlanFixtures.Harness();
        oldWorld.current.set(newWorld.session());

        CommandResult stale = oldWorld.order(oldPlan);
        assertFalse(stale.accepted());
        assertEquals("RTS-PLAN-018", stale.code());
        assertEquals("preview_missing", stale.data().get("staleReason"));
        assertEquals(0, oldWorld.intake.acceptCalls.get());
        assertEquals(0, newWorld.intake.acceptCalls.get());

        // A preview from the new world is needed and then orders normally.
        String freshPlan = PlanFixtures.Harness.planId(previewReady(newWorld));
        CommandResult accepted = oldWorld.order(freshPlan);
        assertTrue(accepted.accepted(), accepted.code() + " " + accepted.messageKey());
        assertEquals(1, newWorld.intake.acceptCalls.get());
        assertEquals(0, oldWorld.intake.acceptCalls.get());

        // Closing/clearing the session drops previews and rejects everything as not ready.
        newWorld.session().close();
        CommandResult closed = oldWorld.order(freshPlan);
        assertFalse(closed.accepted());
        assertEquals("RTS-CMD-002", closed.code());
        assertEquals("rts.automation.step1.plan.no_session", closed.messageKey());
        oldWorld.current.set(null);
        CommandResult noSession = oldWorld.previewReady();
        assertFalse(noSession.accepted());
        assertEquals("RTS-CMD-002", noSession.code());
        assertEquals("rts.automation.step1.plan.no_session", noSession.messageKey());
    }
}
