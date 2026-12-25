package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import java.util.Objects;

/** Facts re-read before every mining action; no tool switching, no simulated right-click. */
public record ToolFacts(String toolKind, String heldItemId, boolean aoe, int durabilityRemaining, int slotCapacity,
        double range, double energy, boolean energySufficient, boolean canBreak, DemolitionTarget target,
        BlockIdentity observedIdentity, GridPos playerFeet, GridPos playerHead, boolean liquidTarget, long observedRevision) {
    public ToolFacts {
        Objects.requireNonNull(toolKind); Objects.requireNonNull(heldItemId); Objects.requireNonNull(target);
        Objects.requireNonNull(observedIdentity); Objects.requireNonNull(playerFeet); Objects.requireNonNull(playerHead);
        if (durabilityRemaining < 0 || slotCapacity < 0 || observedRevision < 0 || !Double.isFinite(range) || range < 0
                || !Double.isFinite(energy) || energy < 0) throw new IllegalArgumentException("invalid tool facts");
    }
}
