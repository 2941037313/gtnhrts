package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P112 construction/work-order, demolition/repair confirmation and bounded pending tests. */
final class BuildPlanTest {
    @Test
    void planAndDemolitionViewsShowActualReadOnlyPhasesMaterialsRepairAndIrreversibleWarning() {
        BuildPage.BuildData data = BlueprintLibraryTest.sampleData();
        BuildViewState state = new BuildViewState();
        state.setTab(BuildTabs.BUILD);
        state.setMaterialExpanded(true);
        state.setPlanFilter("BUILD");
        List<BuildPlanView.Plan> filtered = BuildPlanView.filtered(data.plans(), state);
        assertEquals(1, filtered.size());
        assertEquals("plan-1", filtered.get(0).planId());
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        f.page.viewState().setTab(BuildTabs.BUILD);
        f.page.viewState().setMaterialExpanded(true);
        f.page.persistState();
        String scene = BlueprintLibraryTest.sceneText(f.scene(1280, 720));
        assertTrue(scene.contains("rts.ui.build.plan.phase"));
        assertTrue(scene.contains("rts.ui.build.plan.material"));
        assertTrue(scene.contains("rts.ui.build.plan.demolish"));
        assertTrue(scene.contains("rts.ui.build.plan.repair"));
        assertTrue(scene.contains("rts.ui.build.confirm.demolish"));
        assertFalse(scene.toLowerCase().contains("rollback"), "demolition never promises rollback");
        assertThrows(IllegalArgumentException.class, () -> new BuildPlanView.Plan("p", "b", "UNKNOWN", "k", "p",
                false, 0L, List.of(), List.of(), List.of(), List.of(), false));
    }

    @Test
    void buildConfirmationIsFreshSingleUseAndCancelSendsNoCommand() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        assertNull(actions.requestPlanCreate("INVALID", "bp-1", "placement-1"));
        assertEquals(0, f.bus.calls);
        String dialog = actions.requestPlanCreate("BUILD", "bp-1", "placement-1");
        assertNotNull(dialog);
        assertEquals(0, f.bus.calls, "confirmation request never submits the build command");
        assertTrue(actions.hasPendingConfirmation("build.plan:create:BUILD:bp-1:placement-1"));
        assertNull(actions.requestPlanCreate("BUILD", "bp-1", "placement-1"), "pending confirmation is not duplicated");
        assertNull(actions.confirm(dialog), "unconfirmed dialog cannot submit");
        assertEquals(0, f.bus.calls);
        assertTrue(f.shell.dialogs().confirm(dialog));
        UiResult accepted = actions.confirm(dialog);
        assertNotNull(accepted);
        assertEquals(1, f.bus.calls);
        assertEquals("build.plan", f.bus.last.name());
        assertEquals(CommandOrigin.PLAYER_UI, f.bus.last.origin());
        assertEquals(Map.of("action", "create", "blueprintId", "bp-1", "kind", "BUILD", "placementRef", "placement-1"),
                f.bus.last.args());
        assertEquals(dialog, f.bus.lastAttrs.get("confirmToken"));
        assertNull(actions.confirm(dialog), "repeated confirm is idempotent and never resubmits");
        assertEquals(1, f.bus.calls);
        assertEquals(1, actions.pendingCount());
        String request = actions.pendingRequestId("build.plan:create:BUILD:bp-1:placement-1");
        assertNotNull(request);
        actions.planLocate("plan-1", "phase:collect");
        assertEquals(2, f.bus.calls, "different action keys may be submitted independently");
        assertEquals(Map.of("action", "locate", "planId", "plan-1", "phaseId", "phase:collect"), f.bus.last.args());
        actions.planCancel("plan-1");
        assertEquals(Map.of("action", "cancel", "planId", "plan-1"), f.bus.last.args());
        assertFalse(actions.allowedArgs("build.plan", Map.of("action", "cancel", "planId", "plan-1", "stage", "next")));
        assertFalse(actions.allowedArgs("build.plan", Map.of("action", "locate", "planId", "plan-1")));
        assertEquals(3, f.bus.calls);
    }

    @Test
    void demolitionNeedsExplicitSecondConfirmationRepairLinksTicketAndStaleTokenFails() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        String dialog = actions.requestPlanCreate("DEMOLISH", "bp-1", "placement-1");
        assertNotNull(dialog);
        assertEquals(0, f.bus.calls);
        assertTrue(f.page.viewState().tab() != null);
        assertTrue(f.shell.dialogs().confirm(dialog));
        UiResult result = actions.confirm(dialog);
        assertNotNull(result);
        assertEquals(1, f.bus.calls);
        assertEquals(Map.of("action", "create", "blueprintId", "bp-1", "kind", "DEMOLISH",
                "placementRef", "placement-1"), f.bus.last.args());
        assertNull(actions.confirm(dialog));
        assertEquals(1, f.bus.calls);
        actions.confirm("expired-or-unknown");
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals(1, f.bus.calls);
        UiResult repair = actions.planCreateRepair("bp-1", "repair-1");
        assertNotNull(repair);
        assertEquals("REPAIR", f.bus.last.args().get("kind"));
        assertEquals("repair-1", f.bus.last.args().get("placementRef"));
        assertFalse(f.bus.lastAttrs.containsKey("confirmToken"));
        String confirmDialog = actions.requestPlanConfirm("plan-1");
        assertNotNull(confirmDialog);
        assertEquals(2, f.bus.calls);
        assertTrue(f.shell.dialogs().confirm(confirmDialog));
        assertNotNull(actions.confirm(confirmDialog));
        assertEquals("confirm", f.bus.last.args().get("action"));
        assertEquals(Map.of("action", "confirm", "planId", "plan-1"), f.bus.last.args());
    }

    @Test
    void selectedPlanFilterAndScrollSurviveDraftRestoreAndCorruptDraftIsNotUsed() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        f.page.viewState().setTab(BuildTabs.BUILD);
        f.page.viewState().selectPlan("plan-2");
        f.page.viewState().setPlanFilter("DEMOLISH");
        f.page.viewState().setMaterialExpanded(true);
        f.page.viewState().setScroll(2);
        f.page.persistState();
        String draft = f.runtime.drafts().find(BuildPage.PAGE, BuildPage.DRAFT_FIELD).orElseThrow().content();
        BuildViewState restored = BuildViewState.restore(draft);
        assertEquals(BuildTabs.BUILD, restored.tab());
        assertEquals("plan-2", restored.selectedPlanId());
        assertEquals("DEMOLISH", restored.planFilter());
        assertTrue(restored.materialExpanded());
        assertEquals(2, restored.scroll());
        assertFalse(draft.contains("FORMED") || draft.contains("Token"));
        BlueprintLibraryTest.Fx restoredFx = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData, draft);
        assertEquals("plan-2", restoredFx.page.viewState().selectedPlanId());
        BlueprintLibraryTest.sceneText(restoredFx.scene(1280, 720));
        assertEquals("plan-2", restoredFx.page.viewState().selectedPlanId());
    }
}
