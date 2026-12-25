package com.gtnhrts.rts.architect.hologram;

/** Pure degradation choice: native RTS build if available, else manual guidance, else blocked. */
public record HologramDegradePolicy(boolean rtsBuildAvailable, boolean manualGuideAvailable) {
    public static HologramDegradePolicy standard() { return new HologramDegradePolicy(true, true); }
    public static HologramDegradePolicy rtsOnly() { return new HologramDegradePolicy(true, false); }
    public static HologramDegradePolicy manualOnly() { return new HologramDegradePolicy(false, true); }
    public HologramOutcome chooseFallback() {
        if (rtsBuildAvailable) return HologramOutcome.DEGRADED_RTS;
        if (manualGuideAvailable) return HologramOutcome.MANUAL_GUIDE;
        return HologramOutcome.BLOCKED;
    }
}
