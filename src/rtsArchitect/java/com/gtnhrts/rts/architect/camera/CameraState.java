package com.gtnhrts.rts.architect.camera;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Immutable camera slice. Frozen values: zoom 4..64, pitch 30..90 degrees, yaw normalized to
 * [0,360). Owner CAMERA requires an active TOPDOWN camera; PLAYER_VIEW implies inactive PLAYER.
 */
public record CameraState(CameraMode mode, boolean active, int dimension, GridPos focus, double yaw,
        double pitch, double zoomDistance, Owner owner, PlayerViewRestore.Snapshot restoreSnapshot) {
    public static final double MIN_ZOOM = 4.0d;
    public static final double MAX_ZOOM = 64.0d;
    public static final double MIN_PITCH = 30.0d;
    public static final double MAX_PITCH = 90.0d;
    public static final double DEFAULT_YAW = 0.0d;
    public static final double DEFAULT_PITCH = 45.0d;
    public static final double DEFAULT_ZOOM = 16.0d;

    public enum Owner {
        CAMERA,
        UI,
        PLAYER
    }

    public record CameraPosition(double x, double y, double z) {
    }

    public CameraState {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(focus, "focus");
        Objects.requireNonNull(owner, "owner");
        if (dimension < 0) {
            throw new IllegalArgumentException("dimension must be >= 0");
        }
        if (!Double.isFinite(yaw) || !Double.isFinite(pitch) || !Double.isFinite(zoomDistance)) {
            throw new IllegalArgumentException("camera angles/zoom must be finite");
        }
        yaw = normalizeYaw(yaw);
        pitch = Math.max(MIN_PITCH, Math.min(MAX_PITCH, pitch));
        zoomDistance = Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoomDistance));
        if (mode == CameraMode.PLAYER_VIEW) {
            if (active || owner != Owner.PLAYER || restoreSnapshot != null) {
                throw new IllegalArgumentException("PLAYER_VIEW must be inactive PLAYER without snapshot");
            }
        } else if (owner == Owner.CAMERA && !active) {
            throw new IllegalArgumentException("CAMERA ownership requires active TOPDOWN state");
        } else if (owner == Owner.PLAYER && active) {
            throw new IllegalArgumentException("active TOPDOWN cannot be owned by PLAYER");
        }
    }

    public static CameraState initial(int dimension) {
        return new CameraState(CameraMode.PLAYER_VIEW, false, dimension, new GridPos(0, 0, 0), DEFAULT_YAW,
                DEFAULT_PITCH, DEFAULT_ZOOM, Owner.PLAYER, null);
    }

    public static double normalizeYaw(double value) {
        double normalized = value % 360.0d;
        if (normalized < 0.0d) {
            normalized += 360.0d;
        }
        return normalized == 360.0d ? 0.0d : normalized;
    }

    /** Camera orbit position derived only from focus/yaw/pitch/zoom; never writes the world. */
    public CameraPosition position() {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        double horizontal = Math.cos(pitchRad) * zoomDistance;
        double x = focus.x() + 0.5d + Math.sin(yawRad) * horizontal;
        double y = focus.y() + 0.5d + Math.sin(pitchRad) * zoomDistance;
        double z = focus.z() + 0.5d - Math.cos(yawRad) * horizontal;
        return new CameraPosition(x, y, z);
    }
}
