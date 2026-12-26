package com.gtnhrts.rts.addons.exploration.mining;

import java.util.List;
import java.util.Objects;

/** Tool usability only; never synthesizes/repairs/enchants or uses a wrong tool/hand. */
public final class ToolGuard {
    public record Tool(String itemId, String toolClass, boolean present, boolean correctTool, int durability,
            int maxDurability) {
        public Tool {
            Objects.requireNonNull(itemId, "itemId");
            Objects.requireNonNull(toolClass, "toolClass");
            if (durability < 0 || maxDurability < 0) throw new IllegalArgumentException("durability must be >= 0");
        }
    }

    public record Choice(boolean usable, MiningStopReason reason, String itemId) {
        public Choice {
            Objects.requireNonNull(reason == null ? "" : "", "reason");
            if (usable && reason != null) throw new IllegalArgumentException("usable choice has no stop");
            if (!usable && reason == null) throw new IllegalArgumentException("unusable choice needs reason");
        }
    }

    private ToolGuard() {
    }

    public static Choice choose(List<Tool> tools, MiningPolicy policy, String requiredToolClass) {
        Objects.requireNonNull(tools, "tools");
        Objects.requireNonNull(policy, "policy");
        if (requiredToolClass == null || requiredToolClass.isBlank()) {
            return new Choice(false, MiningStopReason.TOOL_MISSING, null);
        }
        boolean correctButLow = false;
        for (Tool tool : tools) {
            Objects.requireNonNull(tool, "tool");
            if (!tool.present() || !tool.correctTool() || !requiredToolClass.equals(tool.toolClass())) continue;
            if (tool.durability() > policy.toolDurabilityReserve()) {
                return new Choice(true, null, tool.itemId());
            }
            correctButLow = true;
        }
        return new Choice(false, correctButLow ? MiningStopReason.TOOL_LOW : MiningStopReason.TOOL_MISSING, null);
    }

    public static boolean canBreak(Tool tool, MiningPolicy policy, String requiredToolClass) {
        Objects.requireNonNull(policy, "policy");
        return tool != null && tool.present() && tool.correctTool() && requiredToolClass != null
                && !requiredToolClass.isBlank() && requiredToolClass.equals(tool.toolClass())
                && tool.durability() > policy.toolDurabilityReserve();
    }
}
