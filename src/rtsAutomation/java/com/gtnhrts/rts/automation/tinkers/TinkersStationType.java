package com.gtnhrts.rts.automation.tinkers;

/** Tinkers workshop station families; stable ids are used in diagnostics only. */
public enum TinkersStationType {
    TOOL_STATION("rts.automation.tinkers.station.toolStation"),
    PART_BUILDER("rts.automation.tinkers.station.partBuilder"),
    SMELTERY("rts.automation.tinkers.station.smeltery"),
    CASTING_TABLE("rts.automation.tinkers.station.castingTable"),
    CASTING_BASIN("rts.automation.tinkers.station.castingBasin");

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
