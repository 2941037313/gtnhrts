package com.gtnhrts.rts.automation.interact.actions;

/** Required held tool class, harvest level, remaining durability and AoE allowance. */
public record ToolRequirement(String toolClass, int minHarvestLevel, int minDurability, boolean allowAoe) {
    public ToolRequirement {
        if (toolClass == null || toolClass.isBlank() || toolClass.length() > 128
                || minHarvestLevel < 0 || minDurability < 0) {
            throw new IllegalArgumentException("tool requirement");
        }
    }
}
