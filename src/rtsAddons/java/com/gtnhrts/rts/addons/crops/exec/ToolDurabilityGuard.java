package com.gtnhrts.rts.addons.crops.exec;

/** Pure read-only tool durability arithmetic. Unknown/already-broken never authorizes damage. */
public final class ToolDurabilityGuard {
    public record ToolState(boolean required, boolean readable, String itemToken, int remaining,
            int damagePerAction, int minimumRemaining) {
        public ToolState {
            itemToken = itemToken == null ? "" : itemToken;
            if (remaining < -1 || damagePerAction < 0 || minimumRemaining < 0) {
                throw new IllegalArgumentException("tool counters");
            }
        }
        public static ToolState none() { return new ToolState(false, true, "", -1, 0, 0); }
        public static ToolState observed(String token, int remaining, int cost, int minimum) {
            return new ToolState(true, true, token, remaining, cost, minimum);
        }
    }
    public record Verdict(boolean allowed, String code, String detail, int remainingAfter) {
        public boolean safeToDestroy() { return allowed; }
    }
    private ToolDurabilityGuard() { }
    public static Verdict check(ToolState tool) {
        if (tool == null || !tool.required()) return new Verdict(true, "", "no-tool-required", -1);
        if (!tool.readable() || tool.itemToken().isBlank() || tool.remaining() < 0) {
            return new Verdict(false, CropExecDiagnostics.TOOL_DURABILITY, "durability-unknown", -1);
        }
        if (tool.remaining() <= 0) {
            return new Verdict(false, CropExecDiagnostics.TOOL_DURABILITY, "tool-already-broken", 0);
        }
        if (tool.damagePerAction() <= 0) {
            return new Verdict(false, CropExecDiagnostics.TOOL_DURABILITY, "durability-cost-unknown", -1);
        }
        long after = (long) tool.remaining() - tool.damagePerAction();
        if (after < tool.minimumRemaining() || after < 0) {
            return new Verdict(false, CropExecDiagnostics.TOOL_DURABILITY, "insufficient-remaining",
                    (int) Math.max(0L, after));
        }
        return new Verdict(true, "", "sufficient", (int) after);
    }
    /** After receipt: a confirmed break with zero/unsafe remainder must stop further destruction. */
    public static Verdict afterReceipt(ToolState tool, int remainingAfter) {
        if (tool == null || !tool.required()) return new Verdict(true, "", "no-tool-required", -1);
        if (remainingAfter < 0 || remainingAfter < tool.minimumRemaining()) {
            return new Verdict(false, CropExecDiagnostics.TOOL_DURABILITY, "tool-stopped-after-use",
                    Math.max(0, remainingAfter));
        }
        return new Verdict(true, "", "tool-safe-after-receipt", remainingAfter);
    }
}
