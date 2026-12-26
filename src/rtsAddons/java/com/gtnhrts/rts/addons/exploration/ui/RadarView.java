package com.gtnhrts.rts.addons.exploration.ui;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.Objects;

/**
 * Coverage ring from explicit loaded/unscanned probes and successful P117 scan boxes. unloaded and
 * unscanned are distinct; predictions never extend coverage; scannedEmpty only for fully known
 * scanned coverage with no measured/inferred signal.
 */
public record RadarView(GridPos center, int radius, int scannedKnown, int unscanned, int unloaded,
        int measuredCount, int inferredCount, int predictedExcluded, boolean stale, boolean partial,
        boolean scannedEmpty, boolean radiusLimited) {
    public RadarView {
        Objects.requireNonNull(center, "center");
        if (radius < 0 || scannedKnown < 0 || unscanned < 0 || unloaded < 0 || measuredCount < 0
                || inferredCount < 0 || predictedExcluded < 0) {
            throw new IllegalArgumentException("negative radar counts");
        }
    }

    public int knownScannedUniverse() {
        return scannedKnown + unscanned;
    }

    public static RadarView unavailable(int x, int y, int z) {
        return new RadarView(new GridPos(x, y, z), 0, 0, 0, 0, 0, 0, 0, true, true, false, true);
    }
}
