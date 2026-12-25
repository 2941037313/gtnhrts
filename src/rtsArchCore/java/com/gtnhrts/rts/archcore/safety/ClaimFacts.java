package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.Bounds;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.List;

/** Claim facts: not installed is not protection; installed but unreadable is UNKNOWN (never allow). */
public record ClaimFacts(boolean installed, boolean readable, List<Bounds> claimed) implements ProtectionSourceProvider {
    public ClaimFacts { claimed = List.copyOf(claimed); if (!installed) readable = false; }
    public static ClaimFacts notInstalled() { return new ClaimFacts(false,false,List.of()); }
    public static ClaimFacts unreadable() { return new ClaimFacts(true,false,List.of()); }
    public static ClaimFacts readable(List<Bounds> regions) { return new ClaimFacts(true,true,regions); }
    @Override public ProtectionVerdict check(GridPos pos, SafetyAction action, long revision) {
        if (!installed) return new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.CLAIM, "claim provider not installed");
        if (!readable) return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.CLAIM, "claim facts unreadable");
        for (Bounds b : claimed) if (inside(b, pos)) return new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.CLAIM, "claimed region");
        return new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.CLAIM, "no claim");
    }
    private static boolean inside(Bounds b, GridPos p) {
        long x=(long)b.min().x(),y=(long)b.min().y(),z=(long)b.min().z();
        return p.x()>=x && p.x()<x+b.size().x() && p.y()>=y && p.y()<y+b.size().y() && p.z()>=z && p.z()<z+b.size().z();
    }
}
