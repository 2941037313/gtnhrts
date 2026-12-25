package com.gtnhrts.rts.ui.host;

/** Dirty-only rendering: arbitrary requestRender calls collapse into at most one frame build. */
public final class RenderThrottle {
    private boolean dirty;
    private long builds;
    private long lastBuildTick = -1L;

    public synchronized void requestRender() {
        dirty = true;
    }

    /** Returns true at most once per tick while dirty, then clears the dirty flag. */
    public synchronized boolean beginFrame(long tick) {
        if (tick < 0L) throw new IllegalArgumentException("tick");
        if (!dirty || tick == lastBuildTick) return false;
        dirty = false;
        lastBuildTick = tick;
        builds++;
        return true;
    }

    public synchronized void invalidate() {
        dirty = true;
    }

    public synchronized boolean dirty() {
        return dirty;
    }

    public synchronized long builds() {
        return builds;
    }
}
