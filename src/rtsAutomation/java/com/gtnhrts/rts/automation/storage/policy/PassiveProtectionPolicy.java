package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.autocore.policy.PolicyRegion;
import com.gtnhrts.rts.autocore.policy.PolicySnapshot;
import com.gtnhrts.rts.autocore.policy.RegionKind;
import java.util.Objects;
import java.util.Set;

/**
 * P047 contribution to the sole C06 ProtectionPolicy boundary. Pure read, idempotent and limited
 * to PASSIVE/PASSIVE_LINE regions; it never composes claim/server/spawn sources.
 */
public final class PassiveProtectionPolicy implements ProtectionPolicy {
    public static final Set<String> ACTIONS = Set.of("PLACE", "BREAK", "CONFIGURE");
    private final PolicyRepository repository;
    private final String worldScope;
    private final int dimension;

    public PassiveProtectionPolicy(PolicyRepository repository, String worldScope, int dimension) {
        this.repository = Objects.requireNonNull(repository, "repository");
        if (worldScope == null || worldScope.isBlank()) {
            throw new IllegalArgumentException("worldScope");
        }
        if (dimension < -128 || dimension > 127) {
            throw new IllegalArgumentException("dimension");
        }
        this.worldScope = worldScope;
        this.dimension = dimension;
    }

    public String worldScope() {
        return worldScope;
    }

    public int dimension() {
        return dimension;
    }

    @Override
    public ProtectionVerdict check(GridPos pos, String action, long revision) {
        if (pos == null || action == null || action.isBlank() || revision < 0L) {
            return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, "invalidQuery");
        }
        String normalized = action.trim().toUpperCase(java.util.Locale.ROOT);
        if (!ACTIONS.contains(normalized)) {
            return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, "unknownAction");
        }
        PolicySnapshot snapshot = repository.snapshot().orElse(null);
        if (snapshot == null || snapshot.readOnly()) {
            return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, "policyUnavailable");
        }
        if (snapshot.revision() != revision) {
            return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.PASSIVE, "staleRevision");
        }
        for (PolicyRegion region : snapshot.rules().regions()) {
            if (!region.enabled() || region.dimension() != dimension || !region.isPassive()) continue;
            if (!region.box().contains(pos.x(), pos.y(), pos.z())) continue;
            ProtectionSource source = region.kind() == RegionKind.PASSIVE_LINE
                    ? ProtectionSource.PASSIVE_LINE : ProtectionSource.PASSIVE;
            return new ProtectionVerdict(ProtectionDecision.DENY, source, "passiveProtected");
        }
        return new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "outsidePassive");
    }
}
