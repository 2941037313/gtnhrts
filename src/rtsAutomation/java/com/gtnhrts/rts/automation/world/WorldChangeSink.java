package com.gtnhrts.rts.automation.world;

/** Optional event-forwarding hook; world changes may also be discovered from the next snapshot fingerprint. */
@FunctionalInterface
public interface WorldChangeSink {

    void onWorldChanged(String reason, long tick);
}
