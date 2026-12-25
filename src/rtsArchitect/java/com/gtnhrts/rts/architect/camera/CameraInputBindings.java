package com.gtnhrts.rts.architect.camera;

/**
 * Injected neutral bindings/sensitivities. Numeric defaults are placeholders for tests/adapter;
 * main must resolve actual Forge/P044 pointer/key bindings and call this record explicitly.
 */
public record CameraInputBindings(int rotateDragButton, int panDragButton, int resetKey, int exitKey,
        int zoomInKey, int zoomOutKey, double rotateSensitivity, double panSensitivity, double zoomStep) {
    public CameraInputBindings {
        if (rotateDragButton < 0 || panDragButton < 0 || rotateDragButton == panDragButton) {
            throw new IllegalArgumentException("drag buttons must be distinct non-negative ids");
        }
        if (resetKey <= 0 || exitKey <= 0 || zoomInKey <= 0 || zoomOutKey <= 0
                || resetKey == exitKey || resetKey == zoomInKey || resetKey == zoomOutKey
                || exitKey == zoomInKey || exitKey == zoomOutKey || zoomInKey == zoomOutKey) {
            throw new IllegalArgumentException("camera keys must be distinct positive codes");
        }
        if (!Double.isFinite(rotateSensitivity) || rotateSensitivity <= 0
                || !Double.isFinite(panSensitivity) || panSensitivity <= 0
                || !Double.isFinite(zoomStep) || zoomStep <= 0 || zoomStep > 32.0d) {
            throw new IllegalArgumentException("invalid camera sensitivities");
        }
    }

    public static CameraInputBindings standard() {
        return new CameraInputBindings(2, 1, 40, 41, 61, 59, 0.5d, 0.25d, 2.0d);
    }

    public boolean isRotateButton(int button) {
        return button == rotateDragButton;
    }

    public boolean isPanButton(int button) {
        return button == panDragButton;
    }

    public boolean isResetKey(int keyCode) {
        return keyCode == resetKey;
    }

    public boolean isExitKey(int keyCode) {
        return keyCode == exitKey;
    }

    public boolean isZoomInKey(int keyCode) {
        return keyCode == zoomInKey;
    }

    public boolean isZoomOutKey(int keyCode) {
        return keyCode == zoomOutKey;
    }
}
