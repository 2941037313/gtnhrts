package com.gtnhrts.rts.ui.page.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CommandOrigin;
import com.gtnhrts.rts.api.ui.UiResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P112 five projection states, material read-only display, wiring dry-run/apply confirmation tests. */
final class ProjectionWiringTest {
    @Test
    void fiveStatesMapToLanguageLabelsAndFilterIsReadOnlyWithoutRecomputingMaterials() {
        assertEquals(java.util.Set.of(ProjectionView.PLACEABLE, ProjectionView.ALREADY_MATCHED,
                ProjectionView.MISSING_MATERIAL, ProjectionView.BLOCKED, ProjectionView.CONFIG_MISMATCH),
                ProjectionView.STATES);
        assertEquals("rts.ui.build.projection.placeable", ProjectionView.stateKey(ProjectionView.PLACEABLE));
        assertEquals("rts.ui.build.projection.matched", ProjectionView.stateKey(ProjectionView.ALREADY_MATCHED));
        assertEquals("rts.ui.build.projection.missing", ProjectionView.stateKey(ProjectionView.MISSING_MATERIAL));
        assertEquals("rts.ui.build.projection.blocked", ProjectionView.stateKey(ProjectionView.BLOCKED));
        assertEquals("rts.ui.build.projection.mismatch", ProjectionView.stateKey(ProjectionView.CONFIG_MISMATCH));
        BuildPage.BuildData data = BlueprintLibraryTest.sampleData();
        BuildViewState state = new BuildViewState();
        state.setProjectionFilter(ProjectionView.MISSING_MATERIAL);
        List<ProjectionView.Projection> filtered = ProjectionView.filtered(data.projections(), state);
        assertEquals(1, filtered.size());
        assertEquals("proj-2", filtered.get(0).projectionId());
        assertTrue(filtered.get(0).stale());
        assertTrue(filtered.get(0).materials().get(0).shortage(), "material shortage comes from P087 facts");
        assertFalse(ProjectionView.filtered(data.projections(), new BuildViewState()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new ProjectionView.Projection("p", "b", "k", "SUCCESS",
                false, 0L, List.of(), List.of(), List.of()));
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        f.page.viewState().setTab(BuildTabs.PROJECTION);
        f.page.viewState().setProjectionFilter(ProjectionView.MISSING_MATERIAL);
        f.page.persistState();
        String scene = BlueprintLibraryTest.sceneText(f.scene(1280, 720));
        assertTrue(scene.contains("rts.ui.build.projection.missing"));
        assertTrue(scene.contains("rts.ui.build.plan.material"), "read-only material summary is shown");
        assertFalse(scene.contains("rts.ui.build.projection.placeable"), "filter hides nonmatching states");
    }

    @Test
    void projectionCommandsWhitelistOnlyIdsAndActions() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        assertNotNull(actions.projectStart("bp-1", "proj-1", "anchor-1"));
        assertEquals("build.project", f.bus.last.name());
        assertEquals(CommandOrigin.PLAYER_UI, f.bus.last.origin());
        assertEquals(Map.of("action", "start", "blueprintId", "bp-1", "projectionId", "proj-1",
                "anchorRef", "anchor-1"), f.bus.last.args());
        assertFalse(f.bus.lastAttrs.containsKey("dryRun"));
        assertNotNull(actions.projectStop("proj-1"));
        assertEquals("build.project", f.bus.last.name());
        assertEquals(Map.of("action", "stop", "projectionId", "proj-1"), f.bus.last.args());
        assertFalse(actions.allowedArgs("build.project", Map.of("action", "start", "blueprintId", "bp-1",
                "projectionId", "proj-1", "anchorRef", "anchor-1", "blocks", "stone")));
        assertFalse(actions.allowedArgs("build.project", Map.of("action", "stop", "blueprintId", "bp-1")));
        assertEquals(2, f.bus.calls);
    }

    @Test
    void wiringPlanIsReadOnlyDryRunApplyNeedsFreshConfirmationAndPendingIsNeverRepeated() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        UiResult planned = actions.wirePlan("plan-1", "route-1", "wire-1");
        assertNotNull(planned);
        assertEquals("build.wire", f.bus.last.name());
        assertEquals(Map.of("action", "plan", "planId", "plan-1", "routeKey", "route-1", "wirePlanId", "wire-1"),
                f.bus.last.args());
        assertEquals("true", f.bus.lastAttrs.get("dryRun"));
        assertTrue(actions.isPending("build.wire:plan:wire-1"));
        actions.wirePlan("plan-1", "route-1", "wire-1");
        assertEquals(1, f.bus.calls, "pending wire plan is not resubmitted");
        assertEquals("RTS-UI-003", actions.failureCode());
        assertEquals("rts.ui.build.state.pending", actions.failureMessageKey());

        String route = actions.requestWireApply("plan-1", "route-1", "wire-1");
        assertNotNull(route);
        assertEquals(1, f.bus.calls, "apply request does not submit before confirmation");
        assertTrue(f.shell.dialogs().confirm(route));
        UiResult applied = actions.confirm(route);
        assertNotNull(applied);
        assertEquals(2, f.bus.calls);
        assertEquals("build.wire", f.bus.last.name());
        assertEquals(Map.of("action", "apply", "planId", "plan-1", "routeKey", "route-1", "wirePlanId", "wire-1"),
                f.bus.last.args());
        assertEquals(route, f.bus.lastAttrs.get("confirmToken"));
        assertNull(f.bus.lastAttrs.get("dryRun"), "apply is never dry-run");
        assertNull(actions.confirm(route), "apply token is single-use");
        assertEquals(2, f.bus.calls);
        assertFalse(actions.allowedArgs("build.wire", Map.of("action", "apply", "wirePlanId", "w",
                "routeKey", "r", "planId", "p", "cost", "99")));

        UiResult cancelled = actions.wireCancel("wire-2");
        assertNotNull(cancelled);
        assertEquals("build.wire", f.bus.last.name());
        assertEquals(Map.of("action", "cancel", "wirePlanId", "wire-2"), f.bus.last.args());
        assertEquals("true", f.bus.lastAttrs.get("dryRun"));
    }

    @Test
    void knownUiFailureAndTimeoutStayFailureWithoutSuccessOrReplay() {
        BlueprintLibraryTest.Fx f = new BlueprintLibraryTest.Fx(BlueprintLibraryTest::sampleData);
        BuildActions actions = f.page.actions();
        UiResult pending = actions.projectStop("proj-1");
        assertNotNull(pending);
        String request = pending.requestId();
        f.bridge.acceptResult(new UiResult(request, false, "RTS-UI-008", "", false, null, Map.of()));
        f.bridge.tick(1L);
        actions.refresh();
        assertEquals(0, actions.pendingCount());
        assertEquals("RTS-UI-008", actions.failureCode());
        assertEquals("rts.ui.build.state.outcomeUnknown", actions.failureMessageKey());
        assertEquals("", actions.lastAcceptedRequestId());
        assertEquals(1, f.bus.calls, "failed/unknown command is never resent automatically");
    }
}
