package com.gtnhrts.rts.automation.storage.modded;

/** Six plan-level read-only container kinds; optional mod ids are never loaded by this enum. */
public enum ModdedKind {
    DRAWER("drawer", "StorageDrawers"),
    GT_TANK("gt.tank", "gregtech"),
    GT_MACHINE("gt.machine", "gregtech"),
    BACKPACK("backpack", "Backpack"),
    GENERIC_INVENTORY("modded.inventory", null),
    GENERIC_FLUID("modded.fluid", null);
    private final String providerId, modId;
    ModdedKind(String providerId, String modId) { this.providerId = providerId; this.modId = modId; }
    public String providerId() { return providerId; }
    public String modId() { return modId; }
    public boolean readOnly() { return true; }
}
