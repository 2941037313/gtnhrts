package com.gtnhrts.rts.ui.page.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.List;
import org.junit.jupiter.api.Test;

final class RecipeActionTest {
    @Test
    void actionsBuildOnlyWhitelistedPlayerUiCommandsWithNoOptimisticBusinessState() {
        RecipeTestFixture f = new RecipeTestFixture();
        RecipeActions.Outcome select = f.actions.selectNode(f.state, "n1", "recipe-1", "alt-1");
        assertTrue(select.submitted() && select.awaitingVerification());
        var c0 = f.commands.get(0);
        assertEquals(RecipeActions.SELECT, c0.type());
        assertEquals(CommandOrigin.PLAYER_UI, c0.origin());
        assertEquals(java.util.Set.of("nodeKey", "recipeKey", "alternativeKey"),
                java.util.Set.copyOf(c0.args().keySet()));
        assertEquals("n1", c0.args().get("nodeKey"));
        assertEquals("recipe-1", c0.args().get("recipeKey"));
        assertEquals("alt-1", c0.args().get("alternativeKey"));
        assertFalse(c0.dryRun());
        assertEquals("", c0.confirmToken() == null ? "" : c0.confirmToken());
        assertEquals("", f.state.selectedNodeKey(), "command acceptance does not optimistically select");
        assertEquals("", f.state.previewPlanId());
        RecipeActions.Outcome duplicate = f.actions.selectNode(f.state, "n1", "recipe-1", "alt-1");
        assertFalse(duplicate.submitted());
        assertEquals(RecipeActions.CODE_PENDING_OR_TIMEOUT, duplicate.code());
        assertEquals(select.requestId(), duplicate.requestId());
        assertEquals(1, f.commands.size(), "same pending intent never resubmits");
        f.actions.observeRevision(f.state, "rev2");
        RecipeActions.Outcome retryAfterReadback = f.actions.selectNode(f.state, "n1", "recipe-1", "alt-1");
        assertTrue(retryAfterReadback.submitted());
        assertNotEquals(select.requestId(), retryAfterReadback.requestId());

        f.commandHandler = cmd -> new UiResult(cmd.requestId(), true, "ACCEPTED", "rts.ui.recipe.state.pending",
                false, "rev2", null);
        RecipeActions.Outcome pick = f.actions.pickManual(f.state, "item:ore", "recipe-1");
        assertTrue(pick.submitted() && pick.awaitingVerification(), "ok without pending still awaits view revision");
        var c1 = f.commands.get(2);
        assertEquals(RecipeActions.PICK, c1.type());
        assertEquals(java.util.Set.of("itemKey", "recipeKey"), java.util.Set.copyOf(c1.args().keySet()));
        assertEquals("item:ore", c1.args().get("itemKey"));
        assertFalse(c1.dryRun());
        assertEquals("", f.state.manualKey());

        // Preview is acknowledged asynchronously here so the pending guard is exercised; a terminal
        // (non-pending) preview acknowledgement releases it immediately for the next preview request.
        f.commandHandler = cmd -> new UiResult(cmd.requestId(), true, "ACCEPTED", "rts.ui.recipe.state.pending",
                true, "rev2", null);
        RecipeActions.Outcome preview = f.actions.preview(f.state, "recipe-1", 2);
        assertTrue(preview.submitted());
        var c2 = f.commands.get(3);
        assertEquals(RecipeActions.PREVIEW, c2.type());
        // W4 rejects a planId preview arg: preview is keyed by the canonical recipe key + craft count.
        assertEquals(java.util.Set.of("recipeKey", "quantity"), java.util.Set.copyOf(c2.args().keySet()));
        assertEquals("recipe-1", c2.args().get("recipeKey"));
        assertEquals("2", c2.args().get("quantity"));
        assertEquals("", c2.confirmToken() == null ? "" : c2.confirmToken());
        assertTrue(c2.dryRun());
        assertEquals("", f.state.previewPlanId(), "preview request itself does not mutate confirmed preview state");
        // Only whitelist data goes into args; no names, coordinates, seed, logs or raw stack.
        for (var cmd : f.commands) {
            assertTrue(cmd.args().keySet().stream().allMatch(k -> List.of("nodeKey", "recipeKey", "alternativeKey",
                    "itemKey", "planId", "quantity", "action", "targetKind", "targetKey").contains(k)));
            assertTrue(cmd.args().values().stream().allMatch(v -> v instanceof String));
        }
        // A duplicate preview click while the first request is still pending never resubmits.
        RecipeActions.Outcome duplicatePreview = f.actions.preview(f.state, "recipe-1", 2);
        assertFalse(duplicatePreview.submitted());
        assertEquals(RecipeActions.CODE_PENDING_OR_TIMEOUT, duplicatePreview.code());
        assertEquals(4, f.commands.size());
    }

    @Test
    void previewUsesDefaultQuantityOneAndRejectsOutOfRangeCraftCounts() {
        RecipeTestFixture f = new RecipeTestFixture();
        RecipeActions.Outcome one = f.actions.preview(f.state, "recipe-1");
        assertTrue(one.submitted());
        assertEquals("1", f.commands.get(0).args().get("quantity"));
        assertFalse(f.actions.preview(f.state, "recipe-1", 0).submitted());
        assertFalse(f.actions.preview(f.state, "recipe-1", 17).submitted());
        assertFalse(f.actions.preview(f.state, "recipe-1", 64).submitted());
        assertFalse(f.actions.preview(f.state, " ", 1).submitted());
        assertEquals(1, f.commands.size(), "invalid previews are rejected before building a command");
    }

    @Test
    void orderCarriesTheCraftQuantityOnlyWhenProvided() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.state.observeRevision("rev1");
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, false, false);
        f.state.setPreviewPlanId("plan-1");
        f.previewView.refresh(f.state);
        assertTrue(f.actions.order(f.state, f.previewView.preview(), "plan-1", "recipe-1", 3)
                .awaitingConfirmation());
        var req = f.confirmSink.requests.get(0);
        f.confirmSink.approved.put(req.id(), req);
        RecipeActions.Outcome submitted = f.actions.takeOrderConfirmation(f.state);
        assertTrue(submitted.submitted());
        var order = f.commands.get(0);
        assertEquals(java.util.Set.of("planId", "recipeKey", "quantity"),
                java.util.Set.copyOf(order.args().keySet()));
        assertEquals("plan-1", order.args().get("planId"));
        assertEquals("recipe-1", order.args().get("recipeKey"));
        assertEquals("3", order.args().get("quantity"));
        assertEquals(req.id(), order.confirmToken());
        assertFalse(order.dryRun());
    }

    @Test
    void rejectedOrUncertainSubmissionsNeverLookAcceptedAndNeverReplay() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.commandHandler = cmd -> new UiResult(cmd.requestId(), false, "RTS-UI-003",
                "rts.ui.recipe.state.outcomeUnknown", false, "", null);
        RecipeActions.Outcome rejected = f.actions.pickManual(f.state, "item:x", "recipe-x");
        assertFalse(rejected.submitted());
        assertEquals("RTS-UI-003", rejected.code());
        assertFalse(f.actions.anyPending(), "definitive rejection releases the guard but never retries");
        int calls = f.commands.size();
        f.commandHandler = cmd -> {
            throw new IllegalStateException("transport lost");
        };
        RecipeActions.Outcome uncertain = f.actions.pickManual(f.state, "item:x", "recipe-x");
        assertFalse(uncertain.submitted());
        assertEquals(RecipeActions.CODE_PENDING_OR_TIMEOUT, uncertain.code());
        assertTrue(f.actions.anyPending(), "exception/timeout remains guarded until a fresh readback revision");
        RecipeActions.Outcome blocked = f.actions.pickManual(f.state, "item:x", "recipe-x");
        assertFalse(blocked.submitted());
        assertEquals(calls + 1, f.commands.size(), "uncertain call is never replayed automatically");
        assertFalse(f.actions.isPending("preview|unrelated|recipe"));
        f.actions.observeRevision(f.state, "rev-next");
        f.commandHandler = cmd -> new UiResult(cmd.requestId(), true, "OK", "rts.ui.recipe.state.pending",
                true, "rev-next", null);
        RecipeActions.Outcome afterFresh = f.actions.pickManual(f.state, "item:x", "recipe-x");
        assertTrue(afterFresh.submitted());
        assertEquals(calls + 2, f.commands.size());
    }

    @Test
    void orderNeedsReadyPreviewExplicitSecondConfirmationAndOneShotTokenNeverOptimistic() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.state.observeRevision("rev1");
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, false, false);
        f.state.setPreviewPlanId("plan-1");
        f.previewView.refresh(f.state);
        assertEquals(RecipePreviewView.State.READY, f.previewView.state());
        assertTrue(f.previewView.canOrder(f.state));
        RecipeActions.Outcome request = f.actions.order(f.state, f.previewView.preview(), "plan-1", "recipe-1");
        assertFalse(request.submitted());
        assertTrue(request.awaitingConfirmation());
        assertEquals(0, f.commands.size(), "order command not built before explicit confirmation");
        assertEquals(1, f.confirmSink.requests.size());
        var req = f.confirmSink.requests.get(0);
        assertEquals("rts.ui.recipe.title", req.titleKey());
        assertEquals("rts.ui.recipe.confirm.order", req.messageKey());
        assertEquals("recipe.order:plan-1", req.actionId());
        assertTrue(req.dangerous());
        // No confirmation yet (cancel/pending/expired) sends nothing and never auto-resubmits.
        RecipeActions.Outcome stillWaiting = f.actions.takeOrderConfirmation(f.state);
        assertFalse(stillWaiting.submitted());
        assertTrue(stillWaiting.awaitingConfirmation());
        assertEquals(0, f.commands.size());
        RecipeActions.Outcome duplicateOrder = f.actions.order(f.state, f.previewView.preview(), "plan-1", "recipe-1");
        assertFalse(duplicateOrder.submitted());
        assertEquals(1, f.confirmSink.requests.size(), "no duplicate dialog for pending order");
        // One-shot confirmation delivers the exact token once; order is built with confirmToken=request.id.
        f.confirmSink.approved.put(req.id(), req);
        RecipeActions.Outcome submitted = f.actions.takeOrderConfirmation(f.state);
        assertTrue(submitted.submitted());
        assertFalse(f.actions.awaitingOrderConfirmation());
        assertEquals(1, f.commands.size());
        var order = f.commands.get(0);
        assertEquals(RecipeActions.ORDER, order.type());
        assertEquals(CommandOrigin.PLAYER_UI, order.origin());
        assertEquals(req.id(), order.confirmToken());
        assertEquals(java.util.Set.of("planId", "recipeKey"), java.util.Set.copyOf(order.args().keySet()));
        assertEquals("plan-1", order.args().get("planId"));
        assertEquals("recipe-1", order.args().get("recipeKey"));
        assertFalse(order.dryRun());
        RecipeActions.Outcome secondTake = f.actions.takeOrderConfirmation(f.state);
        assertFalse(secondTake.submitted());
        assertEquals(1, f.commands.size(), "confirmation is never delivered/executed twice");
        assertEquals("", f.state.selectedNodeKey());
        assertEquals("", f.state.manualKey());
    }

    @Test
    void orderCancelStalePreviewOrWrongPlanAndPreviewFailuresNeverSubmit() {
        RecipeTestFixture f = new RecipeTestFixture();
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, false, false);
        f.state.setPreviewPlanId("plan-1");
        f.previewView.refresh(f.state);
        assertFalse(f.actions.order(f.state, f.previewView.preview(), "other-plan", "recipe-1").submitted());
        assertEquals(0, f.confirmSink.requests.size());
        assertTrue(f.actions.order(f.state, f.previewView.preview(), "plan-1", "recipe-1").awaitingConfirmation());
        String dialog = f.actions.pendingOrderDialogId();
        f.confirmSink.approved.put(dialog, f.confirmSink.requests.get(0));
        assertTrue(f.actions.cancelOrderConfirmation());
        assertFalse(f.actions.takeOrderConfirmation(f.state).submitted());
        assertEquals(0, f.commands.size(), "cancelled order never sends later confirmation");
        assertFalse(f.actions.awaitingOrderConfirmation());

        assertTrue(f.actions.order(f.state, f.previewView.preview(), "plan-1", "recipe-1").awaitingConfirmation());
        String dialog2 = f.actions.pendingOrderDialogId();
        f.confirmSink.approved.put(dialog2, f.confirmSink.requests.get(1));
        f.state.setPreviewPlanId("plan-changed");
        assertFalse(f.actions.takeOrderConfirmation(f.state).submitted());
        assertEquals(0, f.commands.size(), "stale confirmed plan cannot order");

        for (RecipePreviewView.Preview p : List.of(
                preview("plan-2", "recipe-2", "rev1", false, true, false, false),
                preview("plan-2", "recipe-2", "rev1", true, false, false, false),
                preview("plan-2", "recipe-2", "rev1", true, true, true, false),
                preview("plan-2", "recipe-2", "rev1", true, true, false, true))) {
            f.previewValue = p;
            f.state.setPreviewPlanId("plan-2");
            f.previewView.refresh(f.state);
            assertFalse(f.previewView.canOrder(f.state), p.toString());
            assertFalse(f.actions.order(f.state, f.previewView.preview(), "plan-2", "recipe-2").submitted(), p.toString());
        }
        assertEquals(2, f.confirmSink.requests.size(), "refused preview states never request confirmation");
        assertEquals(0, f.commands.size());
    }

    @Test
    void previewProjectionReadsOnlyPortAndRefusesMismatchedStaleOrMissingPlan() {
        RecipeTestFixture f = new RecipeTestFixture();
        RecipePreviewView previewView = f.previewView;
        assertNullState(previewView.refresh(f.state));
        assertEquals(RecipePreviewView.State.IDLE, previewView.state());
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, false, false);
        f.state.setPreviewPlanId("plan-1");
        f.previewValue = preview("wrong-plan", "recipe-1", "rev1", true, true, false, false);
        assertEquals(RecipePreviewView.State.UNAVAILABLE, stateAfter(previewView, f.state));
        assertFalse(previewView.canOrder(f.state));
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, true, false);
        assertEquals(RecipePreviewView.State.REFUSED, stateAfter(previewView, f.state));
        f.previewValue = preview("plan-1", "recipe-1", "rev1", true, true, false, true);
        assertEquals(RecipePreviewView.State.AWAITING, stateAfter(previewView, f.state));
        assertFalse(previewView.canOrder(f.state));
        f.previewValue = preview("plan-1", "recipe-1", "rev2", true, true, false, false);
        RecipePreviewView.Preview shown = previewView.show("plan-1");
        assertEquals(RecipePreviewView.State.READY, previewView.state());
        assertEquals("rev2", shown.revision());
        assertTrue(previewView.canOrder(f.state));
        assertEquals(0, f.commands.size(), "reading preview never submits preview/order");
    }

    private static RecipePreviewView.Preview preview(String planId, String recipeKey, String rev, boolean ready,
            boolean canSubmit, boolean stale, boolean awaiting) {
        return new RecipePreviewView.Preview(planId, recipeKey, rev, 1L, ready, canSubmit,
                List.of(new RecipePreviewView.Line("gt:iron", "rts.recipe.iron", 5, 10, 5)),
                List.of(new RecipePreviewView.Step(0, "rts.recipe.step.smelt", "")), List.of("rts.recipe.gap"),
                "rts.ui.recipe.state.pending", stale, awaiting, "");
    }

    private static void assertNullState(RecipePreviewView.Preview preview) {
        assertEquals(null, preview);
    }

    private static RecipePreviewView.State stateAfter(RecipePreviewView view, RecipeViewState state) {
        view.refresh(state);
        return view.state();
    }
}
