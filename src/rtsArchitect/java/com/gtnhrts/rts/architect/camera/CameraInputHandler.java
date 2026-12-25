package com.gtnhrts.rts.architect.camera;

import java.util.Objects;

/**
 * Consumes wheel/drag/camera keys ONLY while the camera owns input and the UI gate allows it.
 * Every other state returns false (pass through) and cancels an in-progress drag; no queue survives
 * ownership changes. This neutral class performs no global key registration or Screen operations.
 */
public final class CameraInputHandler {
    public enum DragMode {
        NONE,
        ROTATE,
        PAN
    }

    private final TopdownCameraController controller;
    private final CameraInputBindings bindings;
    private final CameraUiGate gate;
    private DragMode dragMode = DragMode.NONE;
    private int dragButton = -1;

    public CameraInputHandler(TopdownCameraController controller, CameraInputBindings bindings, CameraUiGate gate) {
        this.controller = Objects.requireNonNull(controller, "controller");
        this.bindings = Objects.requireNonNull(bindings, "bindings");
        this.gate = Objects.requireNonNull(gate, "gate");
    }

    public DragMode dragMode() {
        return dragMode;
    }

    public boolean isDragging() {
        return dragMode != DragMode.NONE;
    }

    public void cancelDrag() {
        dragMode = DragMode.NONE;
        dragButton = -1;
    }

    private boolean canConsume(CameraUiGate.Observation observation) {
        CameraState state = controller.state();
        return state.mode() == CameraMode.TOPDOWN && state.active()
                && state.owner() == CameraState.Owner.CAMERA && gate.cameraInputAllowed(observation);
    }

    private boolean blocked(CameraUiGate.Observation observation) {
        if (!canConsume(observation)) {
            cancelDrag();
            return true;
        }
        return false;
    }

    public boolean handleScroll(double wheelDelta, CameraUiGate.Observation observation) {
        if (!Double.isFinite(wheelDelta) || wheelDelta == 0.0d || blocked(observation)) {
            return false;
        }
        controller.zoomBy(wheelDelta > 0.0d ? -bindings.zoomStep() : bindings.zoomStep());
        return true;
    }

    public boolean handleKey(int keyCode, CameraUiGate.Observation observation) {
        if (blocked(observation)) {
            return false;
        }
        if (bindings.isResetKey(keyCode)) {
            controller.resetView();
            return true;
        }
        if (bindings.isExitKey(keyCode)) {
            controller.exitTopdown();
            return true;
        }
        if (bindings.isZoomInKey(keyCode)) {
            controller.zoomBy(-bindings.zoomStep());
            return true;
        }
        if (bindings.isZoomOutKey(keyCode)) {
            controller.zoomBy(bindings.zoomStep());
            return true;
        }
        return false;
    }

    public boolean handleMouseButton(int button, boolean pressed, CameraUiGate.Observation observation) {
        if (!pressed) {
            if (dragMode != DragMode.NONE && button == dragButton) {
                boolean allowed = !blocked(observation);
                DragMode previous = dragMode;
                dragButton = -1;
                dragMode = DragMode.NONE;
                return allowed && previous != DragMode.NONE;
            }
            return false;
        }
        if (blocked(observation)) {
            return false;
        }
        if (bindings.isRotateButton(button)) {
            dragMode = DragMode.ROTATE;
            dragButton = button;
            return true;
        }
        if (bindings.isPanButton(button)) {
            dragMode = DragMode.PAN;
            dragButton = button;
            return true;
        }
        return false;
    }

    public boolean handleMouseMove(double deltaX, double deltaY, CameraUiGate.Observation observation) {
        if (dragMode == DragMode.NONE || !Double.isFinite(deltaX) || !Double.isFinite(deltaY)) {
            return false;
        }
        if (blocked(observation)) {
            return false;
        }
        if (dragMode == DragMode.ROTATE) {
            controller.rotate(deltaX * bindings.rotateSensitivity(), deltaY * bindings.rotateSensitivity());
            return true;
        }
        if (dragMode == DragMode.PAN) {
            controller.panByDrag(-deltaX * bindings.panSensitivity(), -deltaY * bindings.panSensitivity());
            return true;
        }
        return false;
    }
}
