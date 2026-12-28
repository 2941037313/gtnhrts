package com.gtnhrts.rts.automation.tinkers;

/** Tinkers workshop station families; stable ids are used in diagnostics only. */
public enum TinkersStationType {
    TOOL_STATION("rts.tinkers.station.toolStation"),
    PART_BUILDER("rts.tinkers.station.partBuilder"),
    SMELTERY("rts.tinkers.station.smeltery"),
    CASTING_TABLE("rts.tinkers.station.castingTable"),
    CASTING_BASIN("rts.tinkers.station.castingBasin");

    public final String labelKey;

    TinkersStationType(String labelKey) {
        this.labelKey = labelKey;
    }

    public boolean toolStation() {
        return this == TOOL_STATION;
    }

    public boolean fluidStation() {
        return this == SMELTERY || this == CASTING_TABLE || this == CASTING_BASIN;
    }
}
