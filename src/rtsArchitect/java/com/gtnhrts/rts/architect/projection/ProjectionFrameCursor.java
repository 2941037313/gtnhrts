package com.gtnhrts.rts.architect.projection;

/** Next-frame continuation; emitted* are cumulative for the current pass and reset after complete. */
public record ProjectionFrameCursor(int nextIndex, int emittedCells, int emittedFaces, boolean complete) {
    public ProjectionFrameCursor {
        if (nextIndex < 0 || emittedCells < 0 || emittedFaces < 0)
            throw new IllegalArgumentException("negative cursor fields");
    }
    public static ProjectionFrameCursor initial() { return new ProjectionFrameCursor(0, 0, 0, false); }
}
