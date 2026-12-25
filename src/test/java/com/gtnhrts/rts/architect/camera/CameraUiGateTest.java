package com.gtnhrts.rts.architect.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class CameraUiGateTest {
    @Test
    void anyScreenChatPauseOrRtsPanelYieldsInputAndCancelsDragWithoutClosingOrStealingUi() {
        for (String trigger : List.of("screen", "chat", "paused", "rts-panel")) {
            CameraTestFixture f = new CameraTestFixture();
            f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
            assertTrue(f.handler.handleMouseButton(f.bindings.rotateDragButton(), true, f.available(7L, 11L)));
            assertEquals(CameraInputHandler.DragMode.ROTATE, f.handler.dragMode());
            double yawBefore = f.controller.state().yaw();
            CameraUiGate.Observation obs = switch (trigger) {
                case "screen" -> f.ui(8L, 12L, true, false, false, false, true);
                case "chat" -> f.ui(8L, 12L, false, true, false, false, true);
                case "paused" -> f.ui(8L, 12L, false, false, true, false, true);
                default -> f.ui(8L, 12L, false, false, false, true, true);
            };
            CameraState state = f.controller.tick(obs);
            assertEquals(CameraMode.TOPDOWN, state.mode(), trigger);
            assertTrue(state.active(), trigger);
            assertEquals(CameraState.Owner.UI, state.owner(), trigger);
            assertEquals(1, f.releaseCalls[0], trigger);
            assertEquals(CameraDiagnostics.YieldReason.UI_OPEN, f.diagnostics.latest().orElseThrow().reason());
            assertFalse(f.handler.handleMouseMove(100.0d, 100.0d, obs), trigger);
            assertFalse(f.handler.isDragging(), trigger);
            assertEquals(yawBefore, f.controller.state().yaw(), trigger);
            assertFalse(f.handler.handleScroll(1.0d, obs), trigger);
            assertFalse(f.handler.handleMouseButton(f.bindings.panDragButton(), true, obs), trigger);
            assertFalse(f.handler.handleKey(f.bindings.resetKey(), obs), trigger);
            assertEquals(f.playerView, f.restore.saved().orElseThrow(), "UI yield keeps snapshot, does not restore");
            assertEquals(0, f.restore.restoredCount(), trigger);
            assertEquals(1, f.releaseCalls[0], trigger);
        }
    }

    @Test
    void closingUiDoesNotAutoReacquireUntilExplicitActivationAndSnapshotIsNotOverwritten() {
        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
        double yawBefore = f.controller.state().yaw();
        f.controller.tick(f.ui(8L, 11L, true, false, false, false, true));
        CameraUiGate.Observation closed = f.available(9L, 12L);
        CameraState stillYielded = f.controller.tick(closed);
        assertEquals(CameraState.Owner.UI, stillYielded.owner());
        assertTrue(stillYielded.active());
        assertFalse(f.handler.handleScroll(1.0d, closed));
        assertFalse(f.handler.handleMouseMove(30.0d, 0.0d, closed));
        assertEquals(yawBefore, f.controller.state().yaw());
        assertEquals(1, f.releaseCalls[0]);

        CameraState reacquired = f.controller.activateCameraInput(new PlayerViewRestore.Snapshot(310, 5, 1, 70.0d),
                new GridPos(5, 65, 5), f.bounds, f.available(10L, 13L));
        assertEquals(CameraState.Owner.CAMERA, reacquired.owner());
        assertTrue(reacquired.active());
        assertEquals(f.playerView, f.restore.saved().orElseThrow(), "explicit reacquire does not overwrite original");
        assertEquals(1, f.restore.savedCount());
        assertTrue(f.handler.handleScroll(1.0d, f.available(10L, 14L)));
        assertEquals(14.0d, f.controller.state().zoomDistance());
    }

    @Test
    void enteringWhileUiOpenOrInputUnavailableNeverStealsInputOrSavesView() {
        CameraTestFixture ui = new CameraTestFixture();
        CameraState pending = ui.controller.enterTopdown(ui.playerView, new GridPos(5, 65, 5), ui.bounds,
                ui.ui(7L, 10L, true, true, true, true, true));
        assertEquals(CameraMode.TOPDOWN, pending.mode());
        assertFalse(pending.active());
        assertEquals(CameraState.Owner.UI, pending.owner());
        assertEquals(0, ui.restore.savedCount());
        assertEquals(0, ui.releaseCalls[0]);
        CameraState stillPending = ui.controller.tick(ui.available(8L, 11L));
        assertFalse(stillPending.active());
        assertEquals(CameraState.Owner.UI, stillPending.owner());
        assertFalse(ui.handler.handleScroll(1.0d, ui.available(8L, 11L)));
        assertEquals(16.0d, ui.controller.state().zoomDistance());
        CameraState explicit = ui.controller.activateCameraInput(ui.playerView, new GridPos(5, 65, 5), ui.bounds,
                ui.available(9L, 12L));
        assertTrue(explicit.active());
        assertEquals(CameraState.Owner.CAMERA, explicit.owner());
        assertEquals(1, ui.restore.savedCount());

        CameraTestFixture unavailable = new CameraTestFixture();
        CameraState degraded = unavailable.controller.enterTopdown(unavailable.playerView, new GridPos(5, 65, 5),
                unavailable.bounds, CameraUiGate.Observation.inputUnavailable(0, 7L, 10L));
        assertEquals(CameraMode.PLAYER_VIEW, degraded.mode());
        assertFalse(degraded.active());
        assertEquals(CameraState.Owner.PLAYER, degraded.owner());
        assertEquals(0, unavailable.restore.savedCount());
        assertEquals(0, unavailable.restore.restoredCount());
        assertEquals(0, unavailable.releaseCalls[0]);
        assertEquals(CameraDiagnostics.YieldReason.INPUT_UNAVAILABLE,
                unavailable.diagnostics.latest().orElseThrow().reason());
        assertFalse(unavailable.handler.handleScroll(1.0d, unavailable.available(7L, 11L)));
        assertEquals(CameraMode.PLAYER_VIEW, unavailable.controller.state().mode());
        assertFalse(unavailable.handler.handleKey(unavailable.bindings.exitKey(), unavailable.available(7L, 11L)));
    }

    @Test
    void activeCameraLosesInputWhenRouteDisappearsThenRestoresViewAndDegradesToPlayerView() {
        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
        f.handler.handleScroll(1.0d, f.available(7L, 11L));
        CameraUiGate.Observation missing = CameraUiGate.Observation.inputUnavailable(0, 8L, 12L);
        CameraState degraded = f.controller.tick(missing);
        assertEquals(CameraMode.PLAYER_VIEW, degraded.mode());
        assertFalse(degraded.active());
        assertEquals(CameraState.Owner.PLAYER, degraded.owner());
        assertEquals(new GridPos(0, 0, 0), degraded.focus());
        assertEquals(1, f.restore.restoredCount());
        assertEquals(List.of(f.playerView), f.restoredViews);
        assertEquals(1, f.releaseCalls[0]);
        assertEquals(CameraDiagnostics.YieldReason.INPUT_UNAVAILABLE, f.diagnostics.latest().orElseThrow().reason());
        f.controller.tick(f.available(9L, 13L));
        assertEquals(CameraMode.PLAYER_VIEW, f.controller.state().mode());
        assertFalse(f.handler.handleScroll(1.0d, f.available(9L, 13L)));
        assertEquals(16.0d, f.controller.state().zoomDistance(), "degraded state is clean and no wheel input was queued");
        assertEquals(CameraMode.PLAYER_VIEW, f.controller.tick(null).mode());
    }

    @Test
    void gateClassificationsAndNoExternalPlanTaskSideEffects() {
        CameraUiGate gate = new CameraUiGate();
        assertEquals(CameraUiGate.Decision.CAMERA_ALLOWED, gate.evaluate(CameraUiGate.Observation.available(0, 1, 2)));
        assertEquals(CameraUiGate.Decision.UI_OPEN,
                gate.evaluate(CameraUiGate.Observation.ui(0, 1, 2, false, true, false, false, false)));
        assertEquals(CameraUiGate.Decision.UI_OPEN,
                gate.evaluate(CameraUiGate.Observation.ui(0, 1, 2, true, false, false, false, false)));
        assertEquals(CameraUiGate.Decision.INPUT_UNAVAILABLE, gate.evaluate(null));
        assertEquals(CameraUiGate.Decision.INPUT_UNAVAILABLE,
                gate.evaluate(CameraUiGate.Observation.inputUnavailable(0, 1, 2)));
        assertEquals(CameraUiGate.Decision.UI_OPEN, gate.evaluate(
                CameraUiGate.Observation.ui(0, 1, 2, false, false, false, true, false)), "UI priority over input");

        CameraTestFixture f = new CameraTestFixture();
        AtomicInteger planRevision = new AtomicInteger(42);
        AtomicInteger taskRevision = new AtomicInteger(77);
        AtomicInteger driverSteps = new AtomicInteger(5);
        String reservation = "reserved-material-sentinel";
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 10L));
        f.controller.rotate(40, 10);
        f.controller.zoomBy(-4);
        f.controller.tick(f.ui(8L, 11L, true, false, false, false, true));
        f.controller.exitTopdown();
        assertEquals(42, planRevision.get());
        assertEquals(77, taskRevision.get());
        assertEquals(5, driverSteps.get());
        assertEquals("reserved-material-sentinel", reservation);
        assertEquals(1, f.restore.restoredCount());
        assertTrue(f.diagnostics.latest().isPresent());
        assertTrue(!f.diagnostics.history().isEmpty() && f.diagnostics.history().size() <= 64);
    }
}
