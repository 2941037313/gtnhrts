package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.Objects;

/** Known inclusive spawn region protects inside; unreadable region is UNKNOWN, never ALLOW. */
public record SpawnRegion(boolean readable, GridPos min, GridPos max) implements ProtectionSourceProvider {
    public SpawnRegion {
        if (readable) { Objects.requireNonNull(min); Objects.requireNonNull(max); if (min.x()>max.x()||min.y()>max.y()||min.z()>max.z()) throw new IllegalArgumentException("spawn bounds"); }
    }
    public static SpawnRegion unreadable() { return new SpawnRegion(false,null,null); }
    public static SpawnRegion readable(GridPos min, GridPos max) { return new SpawnRegion(true,min,max); }
    public boolean contains(GridPos p) {
        return readable && p != null && p.x()>=min.x() && p.x()<=max.x() && p.y()>=min.y() && p.y()<=max.y() && p.z()>=min.z() && p.z()<=max.z();
    }
    @Override public ProtectionVerdict check(GridPos pos, SafetyAction action, long revision) {
        if (!readable) return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.SPAWN, "spawn region unreadable");
        return new ProtectionVerdict(contains(pos) ? ProtectionDecision.DENY : ProtectionDecision.ALLOW, ProtectionSource.SPAWN, contains(pos) ? "spawn protected" : "outside spawn region");
    }
}
