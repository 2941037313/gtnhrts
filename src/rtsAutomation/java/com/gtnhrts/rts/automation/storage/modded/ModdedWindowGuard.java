package com.gtnhrts.rts.automation.storage.modded;

import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.Set;

/** Pure window classification: modded or unknown layouts are never clickable and never closed here. */
public final class ModdedWindowGuard {
    public static final String UNVERIFIED_CODE = "RTS-INT-016";
    private static final Set<String> VANILLA = Set.of("vanilla.chest", "vanilla.trapped_chest", "vanilla.double_chest", "vanilla.hopper", "vanilla.furnace", "vanilla.crafting_table");
    public record GuardDecision(boolean clickable, String code, String messageKey) {
        public GuardDecision {
            if (clickable) { if (code != null || messageKey != null) throw new IllegalArgumentException("allowed decision carries no guard code"); }
            else if (!UNVERIFIED_CODE.equals(code) || messageKey != null) throw new IllegalArgumentException("unverified window decision");
        }
    }
    private ModdedWindowGuard() {}
    public static GuardDecision classify(WindowIdentity identity) {
        if (identity != null && VANILLA.contains(identity.containerType())) return new GuardDecision(true, null, null);
        return new GuardDecision(false, UNVERIFIED_CODE, null);
    }
}
