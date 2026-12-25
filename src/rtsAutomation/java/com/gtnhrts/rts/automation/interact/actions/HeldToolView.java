package com.gtnhrts.rts.automation.interact.actions;

/** Immutable observed held stack/tool facts; unknown AOE capability is explicit, never assumed safe. */
public record HeldToolView(String itemToken, int count, String toolClass, int harvestLevel, int durability,
        int maxDurability, boolean aoeKnown, boolean aoe) {
    public HeldToolView {
        if (itemToken == null) itemToken = "";
        if (toolClass == null) toolClass = "";
        if (count < 0 || harvestLevel < 0 || durability < 0 || maxDurability < 0) throw new IllegalArgumentException("tool facts");
    }
    public boolean empty() { return itemToken.isEmpty(); }
}
