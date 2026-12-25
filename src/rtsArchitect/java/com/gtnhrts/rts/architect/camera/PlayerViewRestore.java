package com.gtnhrts.rts.architect.camera;

import java.util.Objects;
import java.util.Optional;

/**
 * One-shot player view save/restore. The client adapter injects the sink that applies only
 * camera-view fields (yaw/pitch/perspective/FOV); it never moves/restarts a player. No persistence.
 */
public final class PlayerViewRestore {
    public record Snapshot(double yaw, double pitch, int perspective, Double fov) {
        public Snapshot {
            if (!Double.isFinite(yaw) || !Double.isFinite(pitch) || pitch < -90.0d || pitch > 90.0d
                    || perspective < 0 || perspective > 2) {
                throw new IllegalArgumentException("invalid player view snapshot");
            }
            yaw = ((yaw % 360.0d) + 360.0d) % 360.0d;
            if (fov != null && (!Double.isFinite(fov) || fov < 1.0d || fov > 179.0d)) {
                throw new IllegalArgumentException("invalid fov snapshot");
            }
        }
    }

    @FunctionalInterface
    public interface Sink {
        void apply(Snapshot snapshot);
    }

    private final Sink sink;
    private Snapshot saved;
    private int savedCount;
    private int restoredCount;

    public PlayerViewRestore(Sink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    /** First save wins; repeated enters never overwrite the original player view. */
    public synchronized boolean save(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        if (saved != null) {
            return false;
        }
        saved = snapshot;
        savedCount++;
        return true;
    }

    public synchronized boolean hasSaved() {
        return saved != null;
    }

    public synchronized Optional<Snapshot> saved() {
        return Optional.ofNullable(saved);
    }

    /** Applies the snapshot at most once, clears before invoking the sink, and is idempotent. */
    public synchronized Optional<Snapshot> restoreOnce() {
        if (saved == null) {
            return Optional.empty();
        }
        Snapshot snapshot = saved;
        saved = null;
        restoredCount++;
        try {
            sink.apply(snapshot);
        } catch (RuntimeException ignored) {
            // A view-restore failure must not escape into the UI/world thread or retain stuck input.
        }
        return Optional.of(snapshot);
    }

    public synchronized void discard() {
        saved = null;
    }

    public synchronized int savedCount() {
        return savedCount;
    }

    public synchronized int restoredCount() {
        return restoredCount;
    }
}
