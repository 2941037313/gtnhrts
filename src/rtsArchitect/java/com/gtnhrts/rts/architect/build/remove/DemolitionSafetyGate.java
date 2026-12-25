package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.build.ToolCapability;
import java.util.Objects;

/** Pure danger/tool gate. Unknown safety facts fail closed with RTS-BLD-021. */
public final class DemolitionSafetyGate {
    public record Check(boolean ok, String code, String reason) { }
    private DemolitionSafetyGate() { }
    public static Check evaluate(DemolitionTarget target, ProtectionVerdict currentProtection, ToolCapability tool,
            boolean atPlayerFeet, boolean liquid, boolean unbreakable, boolean aoeRequested, boolean slotsAvailable) {
        Objects.requireNonNull(target);
        if (currentProtection == null) return deny("protectionUnknown");
        if (currentProtection.decision() == ProtectionDecision.DENY) return new Check(false, "RTS-BLD-017", "protected");
        if (currentProtection.decision() != ProtectionDecision.ALLOW) return new Check(false, "RTS-BLD-018", "protectionUnknown");
        if (atPlayerFeet) return deny("atPlayerFeet");
        if (liquid) return deny("liquid");
        if (unbreakable) return deny("unbreakable");
        if (aoeRequested) return deny("aoeDisabled");
        if (!slotsAvailable) return deny("noSlot");
        if (tool == null) return deny("toolUnknown");
        if (tool.readOnly() || !tool.canExecute() || !tool.energySufficient() || !tool.deniedReasons().isEmpty()) return deny("toolUnsafe");
        if (tool.kind() == null) return deny("toolUnknown");
        return new Check(true, "", "");
    }
    private static Check deny(String why) { return new Check(false, "RTS-BLD-021", why); }
}
