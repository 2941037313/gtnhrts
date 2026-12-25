package com.gtnhrts.rts.automation.machine;

import java.util.Objects;

/** Scanner result: the immutable snapshot and whether it was served from the exact cache key. */
public record StationScanResult(StationSnapshot snapshot, boolean cacheHit) {

    public StationScanResult {
        Objects.requireNonNull(snapshot, "snapshot");
    }
}
