package com.gtnhrts.rts.autocore.machine;

/** Hard bounds applied while a machine catalog is built. */
public record MachineCatalogLimits(int maxMachines, int maxGroups, int maxStringChars) {

    public static final int DEFAULT_MAX_MACHINES = 512;
    public static final int DEFAULT_MAX_GROUPS = 128;
    public static final int DEFAULT_MAX_STRING_CHARS = 128;

    public MachineCatalogLimits {
        if (maxMachines <= 0) {
            throw new IllegalArgumentException("maxMachines must be > 0");
        }
        if (maxGroups <= 0) {
            throw new IllegalArgumentException("maxGroups must be > 0");
        }
        if (maxStringChars <= 0) {
            throw new IllegalArgumentException("maxStringChars must be > 0");
        }
    }

    public static MachineCatalogLimits standard() {
        return new MachineCatalogLimits(DEFAULT_MAX_MACHINES, DEFAULT_MAX_GROUPS, DEFAULT_MAX_STRING_CHARS);
    }
}
