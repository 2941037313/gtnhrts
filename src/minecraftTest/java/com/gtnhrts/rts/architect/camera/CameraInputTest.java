package com.gtnhrts.rts.architect.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.blueprint.GridPos;
import org.junit.jupiter.api.Test;

/**
 * Neutral contract test for camera input semantics placed in the package's minecraftTest slot.
 * It uses no Minecraft/GLFW/Screen class; actual raw MC input capture is not exercised (unverified).
 */
final class CameraInputTest {
    @Test
    void wheelRotatePanAndKeysAreConsumedOnlyInCameraOwnerAndClamped() {
        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 11L));
        CameraUiGate.Observation obs = f.available(7L, 11L);

        assertTrue(f.handler.handleScroll(1.0d, obs));
        assertEquals(14.0d, f.controller.state().zoomDistance());
        for (int i = 0; i < 40; i++) assertTrue(f.handler.handleScroll(1.0d, obs));
        assertEquals(CameraState.MIN_ZOOM, f.controller.state().zoomDistance());
        for (int i = 0; i < 80; i++) assertTrue(f.handler.handleScroll(-1.0d, obs));
        assertEquals(CameraState.MAX_ZOOM, f.controller.state().zoomDistance());
        assertFalse(f.handler.handleScroll(Double.NaN, obs));

        assertTrue(f.handler.handleKey(f.bindings.resetKey(), obs));
        assertEquals(CameraState.DEFAULT_YAW, f.controller.state().yaw());
        assertEquals(CameraState.DEFAULT_PITCH, f.controller.state().pitch());
        assertEquals(CameraState.DEFAULT_ZOOM, f.controller.state().zoomDistance());

        assertTrue(f.handler.handleMouseButton(f.bindings.rotateDragButton(), true, obs));
        assertEquals(CameraInputHandler.DragMode.ROTATE, f.handler.dragMode());
        assertTrue(f.handler.handleMouseMove(100.0d, 40.0d, obs));
        assertEquals(50.0d, f.controller.state().yaw(), 1e-9);
        assertEquals(65.0d, f.controller.state().pitch(), 1e-9);
        assertTrue(f.handler.handleMouseMove(1000.0d, 1000.0d, obs));
        assertEquals(190.0d, f.controller.state().yaw(), 1e-9);
        assertEquals(CameraState.MAX_PITCH, f.controller.state().pitch());
        assertTrue(f.handler.handleMouseMove(-5000.0d, -5000.0d, obs));
        assertEquals(CameraState.MIN_PITCH, f.controller.state().pitch());
        assertTrue(f.controller.state().yaw() >= 0.0d && f.controller.state().yaw() < 360.0d);
        assertFalse(f.handler.handleMouseMove(Double.NaN, 1.0d, obs), "non-finite motion is ignored");
        assertTrue(f.handler.handleMouseButton(f.bindings.rotateDragButton(), false, obs));
        assertFalse(f.handler.isDragging());
        assertFalse(f.handler.handleMouseMove(10.0d, 10.0d, obs), "motion without held drag button is passed through");

        assertTrue(f.handler.handleMouseButton(f.bindings.panDragButton(), true, obs));
        assertEquals(CameraInputHandler.DragMode.PAN, f.handler.dragMode());
        assertTrue(f.handler.handleMouseMove(100.0d, -40.0d, obs));
        assertEquals(new GridPos(0, 65, 10), f.controller.state().focus(), "pan clamps to snapshot bounds");
        assertTrue(f.handler.handleMouseButton(f.bindings.panDragButton(), false, obs));
        assertFalse(f.handler.isDragging());
        assertEquals(0, f.restore.restoredCount());
        assertEquals(0, f.releaseCalls[0]);
        assertTrue(f.controller.state().position().y() >= f.bounds.minY());

        assertFalse(f.handler.handleKey(999, obs));
        assertFalse(f.handler.handleMouseButton(99, true, obs));
        assertEquals(CameraInputHandler.DragMode.NONE, f.handler.dragMode());
        assertTrue(f.handler.handleKey(f.bindings.zoomInKey(), obs));
        assertEquals(14.0d, f.controller.state().zoomDistance());
        assertTrue(f.handler.handleKey(f.bindings.zoomOutKey(), obs));
        assertEquals(16.0d, f.controller.state().zoomDistance());
        assertTrue(f.handler.handleKey(f.bindings.exitKey(), obs));
        assertEquals(CameraMode.PLAYER_VIEW, f.controller.state().mode());
        assertEquals(CameraState.Owner.PLAYER, f.controller.state().owner());
        assertEquals(1, f.restore.restoredCount());
        assertEquals(1, f.releaseCalls[0]);
        assertFalse(f.handler.handleKey(f.bindings.zoomInKey(), obs), "exited camera owner never consumes keys");
        assertEquals(16.0d, f.controller.state().zoomDistance());
    }

    @Test
    void uiYieldCancelsDragAndPassesInputThroughWithoutStickyCaptureOrAutoReacquire() {
        CameraTestFixture f = new CameraTestFixture();
        assertFalse(f.handler.handleScroll(1.0d, f.available(7L, 10L)));
        assertFalse(f.handler.handleMouseButton(f.bindings.rotateDragButton(), true, f.available(7L, 10L)));
        assertFalse(f.handler.handleKey(f.bindings.exitKey(), f.available(7L, 10L)));
        assertEquals(0, f.restore.savedCount());
        assertEquals(0, f.releaseCalls[0]);

        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 11L));
        CameraUiGate.Observation available = f.available(7L, 12L);
        assertTrue(f.handler.handleMouseButton(f.bindings.rotateDragButton(), true, available));
        assertTrue(f.handler.handleMouseMove(20.0d, 0.0d, available));
        double yawWhileOwned = f.controller.state().yaw();
        assertEquals(10.0d, yawWhileOwned, 1e-9);
        CameraUiGate.Observation ui = f.ui(8L, 13L, true, false, false, false, true);
        f.controller.tick(ui);
        assertEquals(CameraState.Owner.UI, f.controller.state().owner());
        assertEquals(yawWhileOwned, f.controller.state().yaw());
        assertFalse(f.handler.handleMouseMove(50.0d, 50.0d, ui));
        assertFalse(f.handler.isDragging(), "UI ownership change cancels in-progress drag");
        assertEquals(yawWhileOwned, f.controller.state().yaw(), "UI-owned drag delta is never applied");
        assertFalse(f.handler.handleScroll(1.0d, ui));
        assertFalse(f.handler.handleMouseButton(f.bindings.panDragButton(), true, ui));
        assertFalse(f.handler.handleKey(f.bindings.exitKey(), ui), "camera never consumes exit while UI owns input");
        assertEquals(CameraUiGate.Decision.UI_OPEN, new CameraUiGate().evaluate(ui));
        assertEquals(CameraMode.TOPDOWN, f.controller.state().mode(), "UI open does not close/replace Screen");
        assertEquals(0, f.restore.restoredCount(), "UI yield does not restore player view or release snapshot");

        CameraUiGate.Observation closed = f.available(9L, 14L);
        f.controller.tick(closed);
        assertEquals(CameraState.Owner.UI, f.controller.state().owner());
        assertFalse(f.handler.handleMouseMove(10.0d, 10.0d, closed), "old drag is not revived after UI closes");
        assertFalse(f.handler.handleScroll(1.0d, closed));
        cameraReenter(f, closed);
        assertTrue(f.handler.handleScroll(1.0d, f.available(10L, 15L)));
        assertEquals(14.0d, f.controller.state().zoomDistance());
        assertFalse(f.handler.handleMouseMove(10.0d, 10.0d, f.available(10L, 15L)),
                "no stale drag or queued motion survives owner changes");
    }

    @Test
    void bindingsValidateInjectedCodesAndZeroOrUnknownInputPassesThrough() {
        assertThrows(IllegalArgumentException.class, () -> new CameraInputBindings(2, 2, 40, 41, 61, 59,
                0.5d, 0.25d, 2.0d));
        assertThrows(IllegalArgumentException.class, () -> new CameraInputBindings(2, 1, 40, 40, 61, 59,
                0.5d, 0.25d, 2.0d));
        assertThrows(IllegalArgumentException.class, () -> new CameraInputBindings(2, 1, 40, 41, 61, 59,
                0.0d, 0.25d, 2.0d));
        CameraTestFixture f = new CameraTestFixture();
        f.controller.enterTopdown(f.playerView, new GridPos(5, 65, 5), f.bounds, f.available(7L, 11L));
        CameraUiGate.Observation obs = f.available(7L, 11L);
        assertFalse(f.handler.handleScroll(0.0d, obs));
        assertFalse(f.handler.handleMouseButton(77, true, obs));
        assertFalse(f.handler.handleKey(999, obs));
        assertTrue(f.handler.handleMouseButton(f.bindings.panDragButton(), true, obs));
        assertFalse(f.handler.handleMouseMove(Double.POSITIVE_INFINITY, 0.0d, obs),
                "invalid drag sample ignored without throwing");
        assertTrue(f.handler.handleMouseButton(f.bindings.panDragButton(), false, obs));
        assertEquals(new GridPos(5, 65, 5), f.controller.state().focus());
        assertEquals(0, f.restore.restoredCount());
    }

    private static void cameraReenter(CameraTestFixture f, CameraUiGate.Observation observation) {
        CameraState reacquired = f.controller.activateCameraInput(f.playerView, new GridPos(5, 65, 5), f.bounds,
                observation);
        assertEquals(CameraState.Owner.CAMERA, reacquired.owner());
    }
}
