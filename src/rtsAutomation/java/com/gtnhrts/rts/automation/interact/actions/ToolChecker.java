package com.gtnhrts.rts.automation.interact.actions;

/** Pure fail-closed held tool validation; does not infer capability from item names. */
public final class ToolChecker {
    public record Verdict(String code, String reason) {
        public boolean ok() { return code.isEmpty(); }
    }
    private ToolChecker() { }

    public static Verdict check(HeldToolView held, ToolRequirement requirement) {
        if (requirement == null) throw new IllegalArgumentException("requirement");
        if (held == null || held.empty()) return new Verdict(ActionCodes.TOOL_REQUIRED, "held-missing");
        if (!requirement.toolClass().equals(held.toolClass())) {
            return new Verdict(ActionCodes.TOOL_REQUIRED, "tool-class");
        }
        if (held.harvestLevel() < requirement.minHarvestLevel()) {
            return new Verdict(ActionCodes.TOOL_UNSAFE, "harvest-level");
        }
        if (held.durability() < requirement.minDurability()) {
            return new Verdict(ActionCodes.TOOL_UNSAFE, "durability");
        }
        if (!held.aoeKnown()) return new Verdict(ActionCodes.TOOL_UNSAFE, "aoe-unknown");
        if (held.aoe() && !requirement.allowAoe()) return new Verdict(ActionCodes.TOOL_UNSAFE, "aoe-forbidden");
        return new Verdict("", "");
    }
}
