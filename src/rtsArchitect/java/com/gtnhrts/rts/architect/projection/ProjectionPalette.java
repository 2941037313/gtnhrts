package com.gtnhrts.rts.architect.projection;

import com.gtnhrts.rts.api.build.ProjectionStatus;
import java.util.Objects;

/** P088 frozen status colors; the single source of ARGB values for every renderer layer. */
public final class ProjectionPalette {
    public static final int PLACEABLE = 0x8022CC55;
    public static final int ALREADY_MATCHED = 0x60A0A0A0;
    public static final int MISSING_MATERIAL = 0x80FFCC33;
    public static final int BLOCKED = 0x80FF4444;
    public static final int CONFIG_MISMATCH = 0x80FF8800;
    public static final int OUT_OF_RANGE = 0x40FFFFFF;
    public static final int STALE = 0x80AA5555;
    private ProjectionPalette() { }
    public static int argb(ProjectionStatus status, boolean stale) {
        if (stale) return STALE;
        Objects.requireNonNull(status, "status");
        return switch (status) {
            case PLACEABLE -> PLACEABLE;
            case ALREADY_MATCHED -> ALREADY_MATCHED;
            case MISSING_MATERIAL -> MISSING_MATERIAL;
            case BLOCKED -> BLOCKED;
            case CONFIG_MISMATCH -> CONFIG_MISMATCH;
            case OUT_OF_RANGE -> OUT_OF_RANGE;
        };
    }
    public static int staleArgb() { return STALE; }
}
