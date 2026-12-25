package com.gtnhrts.rts.architect.camera;

import java.util.Objects;

/** In-memory workbench camera slice; never persisted, never shared across sessions/tasks. */
public final class CameraWorkspaceState {
    private CameraState state;
    private final CameraDiagnostics diagnostics = new CameraDiagnostics();

    public CameraWorkspaceState() {
        this(CameraState.initial(0));
    }

    public CameraWorkspaceState(CameraState initial) {
        this.state = Objects.requireNonNull(initial, "initial");
    }

    public synchronized CameraState state() {
        return state;
    }

    synchronized void setState(CameraState next) {
        this.state = Objects.requireNonNull(next, "next");
    }

    public CameraDiagnostics diagnostics() {
        return diagnostics;
    }

    public synchronized void clearForNewSession(int dimension) {
        this.state = CameraState.initial(dimension);
        diagnostics.clear();
    }
}
