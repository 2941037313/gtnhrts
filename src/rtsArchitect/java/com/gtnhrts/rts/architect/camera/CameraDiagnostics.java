package com.gtnhrts.rts.architect.camera;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Bounded read-only camera observations with no world/player payload or persistence. */
public final class CameraDiagnostics {
    public enum YieldReason {
        UI_OPEN,
        PLAYER_VIEW,
        INPUT_UNAVAILABLE,
        FOCUS_CLAMPED
    }

    public record Entry(CameraMode mode, GridPos focus, double yaw, double pitch, double zoomDistance,
            long revision, long atTick, YieldReason reason) {
        public Entry {
            Objects.requireNonNull(mode, "mode");
            Objects.requireNonNull(focus, "focus");
            Objects.requireNonNull(reason, "reason");
            if (!Double.isFinite(yaw) || !Double.isFinite(pitch) || !Double.isFinite(zoomDistance)
                    || revision < 0 || atTick < 0) {
                throw new IllegalArgumentException("invalid camera diagnostic values");
            }
        }
    }

    private static final int MAX_ENTRIES = 64;
    private final Deque<Entry> history = new ArrayDeque<>();

    public synchronized void record(CameraState state, long revision, long atTick, YieldReason reason) {
        Objects.requireNonNull(state, "state");
        Entry entry = new Entry(state.mode(), state.focus(), state.yaw(), state.pitch(), state.zoomDistance(),
                Math.max(0L, revision), Math.max(0L, atTick), reason);
        if (history.size() >= MAX_ENTRIES) {
            history.removeFirst();
        }
        history.addLast(entry);
    }

    public synchronized Optional<Entry> latest() {
        return Optional.ofNullable(history.peekLast());
    }

    public synchronized List<Entry> history() {
        return List.copyOf(new ArrayList<>(history));
    }

    public synchronized void clear() {
        history.clear();
    }
}
