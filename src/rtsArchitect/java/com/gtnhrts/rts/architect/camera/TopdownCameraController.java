package com.gtnhrts.rts.architect.camera;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Neutral camera/workbench state machine. Writes only CameraWorkspaceState/diagnostics and calls
 * injected input-release/view-restore sinks; no world, network, Screen, plan, task or driver access.
 */
public final class TopdownCameraController {
    private final CameraWorkspaceState workspace;
    private final PlayerViewRestore restore;
    private final CameraUiGate gate;
    private final Runnable releaseInput;
    private CameraFocusBounds bounds;
    private long lastRevision;
    private long lastAtTick;

    public TopdownCameraController(CameraWorkspaceState workspace, PlayerViewRestore restore,
            CameraFocusBounds bounds, CameraUiGate gate, Runnable releaseInput) {
        this.workspace = Objects.requireNonNull(workspace, "workspace");
        this.restore = Objects.requireNonNull(restore, "restore");
        this.bounds = Objects.requireNonNull(bounds, "bounds");
        this.gate = Objects.requireNonNull(gate, "gate");
        this.releaseInput = releaseInput == null ? () -> { } : releaseInput;
    }

    public CameraState state() {
        return workspace.state();
    }

    public CameraWorkspaceState workspace() {
        return workspace;
    }

    public CameraDiagnostics diagnostics() {
        return workspace.diagnostics();
    }

    public CameraFocusBounds bounds() {
        return bounds;
    }

    public void setBounds(CameraFocusBounds next) {
        this.bounds = Objects.requireNonNull(next, "next");
        CameraState current = workspace.state();
        if (current.mode() == CameraMode.TOPDOWN) {
            GridPos clamped = bounds.clamp(current.focus());
            if (!clamped.equals(current.focus())) {
                workspace.setState(new CameraState(current.mode(), current.active(), current.dimension(), clamped,
                        current.yaw(), current.pitch(), current.zoomDistance(), current.owner(),
                        current.restoreSnapshot()));
                workspace.diagnostics().record(workspace.state(), lastRevision, lastAtTick,
                        CameraDiagnostics.YieldReason.FOCUS_CLAMPED);
            }
        }
    }

    /**
     * Enters/activates TOPDOWN, or explicitly re-acquires input after UI yield. Active TOPDOWN is
     * idempotent. UI open records TOPDOWN inactive/UI without saving or stealing input; unavailable
     * input keeps PLAYER_VIEW inactive. Only an explicit call after UI closes can reacquire.
     */
    public synchronized CameraState enterTopdown(PlayerViewRestore.Snapshot playerView, GridPos preferredFocus,
            CameraFocusBounds newBounds, CameraUiGate.Observation observation) {
        Objects.requireNonNull(playerView, "playerView");
        Objects.requireNonNull(preferredFocus, "preferredFocus");
        Objects.requireNonNull(newBounds, "newBounds");
        this.bounds = newBounds;
        CameraState current = workspace.state();
        if (current.mode() == CameraMode.TOPDOWN && current.active() && current.owner() == CameraState.Owner.CAMERA) {
            return current;
        }
        CameraUiGate.Observation obs = observation;
        long revision = obs == null ? lastRevision : obs.revision();
        long tick = obs == null ? lastAtTick : obs.atTick();
        lastRevision = revision;
        lastAtTick = tick;
        CameraUiGate.Decision decision = gate.evaluate(obs);
        int dimension = obs == null ? current.dimension() : obs.dimension();
        GridPos clamped = newBounds.clamp(preferredFocus);
        if (decision == CameraUiGate.Decision.UI_OPEN) {
            CameraState pending = new CameraState(CameraMode.TOPDOWN, false, dimension, clamped,
                    CameraState.DEFAULT_YAW, CameraState.DEFAULT_PITCH, CameraState.DEFAULT_ZOOM,
                    CameraState.Owner.UI, null);
            workspace.setState(pending);
            workspace.diagnostics().record(pending, revision, tick, CameraDiagnostics.YieldReason.UI_OPEN);
            return pending;
        }
        if (decision == CameraUiGate.Decision.INPUT_UNAVAILABLE) {
            CameraState inactive = CameraState.initial(dimension);
            workspace.setState(inactive);
            workspace.diagnostics().record(inactive, revision, tick,
                    CameraDiagnostics.YieldReason.INPUT_UNAVAILABLE);
            return inactive;
        }
        restore.save(playerView);
        boolean reuse = current.mode() == CameraMode.TOPDOWN && current.dimension() == dimension;
        double yaw = reuse ? current.yaw() : CameraState.DEFAULT_YAW;
        double pitch = reuse ? current.pitch() : CameraState.DEFAULT_PITCH;
        double zoom = reuse ? current.zoomDistance() : CameraState.DEFAULT_ZOOM;
        CameraState entered = new CameraState(CameraMode.TOPDOWN, true, dimension, clamped, yaw, pitch, zoom,
                CameraState.Owner.CAMERA, restore.saved().orElse(playerView));
        workspace.setState(entered);
        if (!clamped.equals(preferredFocus)) {
            workspace.diagnostics().record(entered, revision, tick, CameraDiagnostics.YieldReason.FOCUS_CLAMPED);
        }
        return entered;
    }

    public CameraState activateCameraInput(PlayerViewRestore.Snapshot playerView, GridPos preferredFocus,
            CameraFocusBounds newBounds, CameraUiGate.Observation observation) {
        return enterTopdown(playerView, preferredFocus, newBounds, observation);
    }

    /** Exits/restores once; repeated calls are idempotent and never resurrect the camera. */
    public synchronized CameraState exitTopdown() {
        CameraState current = workspace.state();
        if (current.mode() == CameraMode.PLAYER_VIEW) {
            return current;
        }
        restore.restoreOnce();
        if (current.owner() == CameraState.Owner.CAMERA || current.active()) {
            releaseQuietly();
        }
        CameraState cleared = CameraState.initial(current.dimension());
        workspace.setState(cleared);
        workspace.diagnostics().record(cleared, lastRevision, lastAtTick,
                CameraDiagnostics.YieldReason.PLAYER_VIEW);
        return cleared;
    }

    public CameraState setMode(CameraMode mode, PlayerViewRestore.Snapshot playerView, GridPos preferredFocus,
            CameraFocusBounds newBounds, CameraUiGate.Observation observation) {
        Objects.requireNonNull(mode, "mode");
        return mode == CameraMode.PLAYER_VIEW ? exitTopdown()
                : enterTopdown(playerView, preferredFocus, newBounds, observation);
    }

    /** Per-tick gate: UI open yields input but keeps camera render state; no auto re-acquire. */
    public synchronized CameraState tick(CameraUiGate.Observation observation) {
        if (observation == null) {
            return state();
        }
        lastRevision = observation.revision();
        lastAtTick = observation.atTick();
        CameraState current = workspace.state();
        CameraUiGate.Decision decision = gate.evaluate(observation);
        if (current.mode() == CameraMode.TOPDOWN && current.active()) {
            if (decision == CameraUiGate.Decision.UI_OPEN) {
                if (current.owner() != CameraState.Owner.UI) {
                    releaseQuietly();
                    current = new CameraState(current.mode(), current.active(), current.dimension(), current.focus(),
                            current.yaw(), current.pitch(), current.zoomDistance(), CameraState.Owner.UI,
                            current.restoreSnapshot());
                    workspace.setState(current);
                }
                workspace.diagnostics().record(current, observation.revision(), observation.atTick(),
                        CameraDiagnostics.YieldReason.UI_OPEN);
                return current;
            }
            if (decision == CameraUiGate.Decision.INPUT_UNAVAILABLE) {
                return restoreAndClear(CameraDiagnostics.YieldReason.INPUT_UNAVAILABLE, observation.revision(),
                        observation.atTick(), current.dimension());
            }
            if (current.owner() == CameraState.Owner.CAMERA) {
                return current;
            }
            // UI closed while active but owner=UI: remain yielded until an explicit enter/activation call.
            return current;
        }
        if (current.mode() == CameraMode.TOPDOWN && decision == CameraUiGate.Decision.INPUT_UNAVAILABLE) {
            workspace.setState(CameraState.initial(current.dimension()));
            workspace.diagnostics().record(state(), observation.revision(), observation.atTick(),
                    CameraDiagnostics.YieldReason.INPUT_UNAVAILABLE);
            return state();
        }
        if (current.mode() == CameraMode.TOPDOWN && decision == CameraUiGate.Decision.UI_OPEN) {
            workspace.diagnostics().record(current, observation.revision(), observation.atTick(),
                    CameraDiagnostics.YieldReason.UI_OPEN);
        }
        return current;
    }

    /** Dimension/death/logout/disconnect cleanup: restore first, then clear focus/dimension/input. */
    public synchronized CameraState cleanupForSession(int newDimension) {
        CameraState current = workspace.state();
        long rev = current.mode() == CameraMode.TOPDOWN ? lastRevision : lastRevision;
        if (restore.hasSaved()) {
            restore.restoreOnce();
        }
        if (current.mode() == CameraMode.TOPDOWN) {
            releaseQuietly();
        }
        CameraState cleared = CameraState.initial(newDimension);
        workspace.setState(cleared);
        workspace.diagnostics().record(cleared, rev, lastAtTick, CameraDiagnostics.YieldReason.PLAYER_VIEW);
        return cleared;
    }

    public CameraState onDimensionChanged(int newDimension) {
        if (newDimension < 0) {
            throw new IllegalArgumentException("dimension must be >= 0");
        }
        return cleanupForSession(newDimension);
    }

    public CameraState onDeathOrLogoutOrDisconnect() {
        return cleanupForSession(state().dimension());
    }

    /** Tool/workbench leave releases camera input and restores player view; selection is P095's job. */
    public synchronized CameraState onToolOrWorkbenchLeft() {
        return exitTopdown();
    }

    public synchronized CameraState setFocus(GridPos requested, CameraFocusBounds newBounds) {
        Objects.requireNonNull(requested, "requested");
        this.bounds = Objects.requireNonNull(newBounds, "newBounds");
        CameraState current = workspace.state();
        if (current.mode() != CameraMode.TOPDOWN) {
            return current;
        }
        GridPos clamped = newBounds.clamp(requested);
        CameraState next = new CameraState(current.mode(), current.active(), current.dimension(), clamped,
                current.yaw(), current.pitch(), current.zoomDistance(), current.owner(), current.restoreSnapshot());
        workspace.setState(next);
        if (!clamped.equals(requested)) {
            workspace.diagnostics().record(next, lastRevision, lastAtTick,
                    CameraDiagnostics.YieldReason.FOCUS_CLAMPED);
        }
        return next;
    }

    public CameraState moveFocusBy(int deltaX, int deltaZ) {
        CameraState current = state();
        GridPos requested = new GridPos(current.focus().x() + deltaX, current.focus().y(),
                current.focus().z() + deltaZ);
        return setFocus(requested, bounds);
    }

    public synchronized CameraState zoomBy(double delta) {
        CameraState current = workspace.state();
        if (current.mode() != CameraMode.TOPDOWN || !Double.isFinite(delta)) {
            return current;
        }
        double zoom = Math.max(CameraState.MIN_ZOOM, Math.min(CameraState.MAX_ZOOM,
                current.zoomDistance() + delta));
        CameraState next = new CameraState(current.mode(), current.active(), current.dimension(), current.focus(),
                current.yaw(), current.pitch(), zoom, current.owner(), current.restoreSnapshot());
        workspace.setState(next);
        return next;
    }

    public synchronized CameraState rotate(double yawDelta, double pitchDelta) {
        CameraState current = workspace.state();
        if (current.mode() != CameraMode.TOPDOWN || !Double.isFinite(yawDelta) || !Double.isFinite(pitchDelta)) {
            return current;
        }
        CameraState next = new CameraState(current.mode(), current.active(), current.dimension(), current.focus(),
                current.yaw() + yawDelta, current.pitch() + pitchDelta, current.zoomDistance(), current.owner(),
                current.restoreSnapshot());
        workspace.setState(next);
        return next;
    }

    public int panByDrag(double deltaX, double deltaZ) {
        if (!Double.isFinite(deltaX) || !Double.isFinite(deltaZ)) {
            return 0;
        }
        int dx = (int) Math.round(deltaX);
        int dz = (int) Math.round(deltaZ);
        setFocus(new GridPos(state().focus().x() + dx, state().focus().y(), state().focus().z() + dz), bounds);
        return state().focus().x();
    }

    public synchronized CameraState resetView() {
        CameraState current = workspace.state();
        if (current.mode() != CameraMode.TOPDOWN) {
            return current;
        }
        CameraState next = new CameraState(current.mode(), current.active(), current.dimension(), current.focus(),
                CameraState.DEFAULT_YAW, CameraState.DEFAULT_PITCH, CameraState.DEFAULT_ZOOM, current.owner(),
                current.restoreSnapshot());
        workspace.setState(next);
        return next;
    }

    private CameraState restoreAndClear(CameraDiagnostics.YieldReason reason, long revision, long tick,
            int dimension) {
        restore.restoreOnce();
        releaseQuietly();
        CameraState cleared = CameraState.initial(dimension);
        workspace.setState(cleared);
        workspace.diagnostics().record(cleared, revision, tick, reason);
        return cleared;
    }

    private void releaseQuietly() {
        try {
            releaseInput.run();
        } catch (RuntimeException ignored) {
            // Input-release failures are isolated from the client/world thread.
        }
    }
}
