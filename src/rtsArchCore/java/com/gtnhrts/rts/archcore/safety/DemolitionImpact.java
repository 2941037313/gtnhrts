package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import java.util.List;
import java.util.Objects;

/**
 * Pre-demolition impact evidence. repairRequired/irreversible describe damage already delivered;
 * this package never creates RepairOrder (P092 creates an explicit new task).
 */
public record DemolitionImpact(String orderId, int dimension, List<DemolitionTarget> targets,
        List<GridPos> attachments, List<GridPos> containers, List<GridPos> usages, List<String> sourceLines,
        List<ProtectionVerdict> protections, List<GridPos> dependents, List<DemolitionRisk> risks,
        boolean repairRequired, boolean irreversible, boolean stale, List<SafetyVerdict> blockers,
        boolean complete, boolean truncated, List<GridPos> truncatedTargets) {
    public DemolitionImpact {
        Objects.requireNonNull(orderId); targets=List.copyOf(targets); attachments=List.copyOf(attachments);
        containers=List.copyOf(containers); usages=List.copyOf(usages); sourceLines=List.copyOf(sourceLines);
        protections=List.copyOf(protections); dependents=List.copyOf(dependents); risks=List.copyOf(risks);
        blockers=List.copyOf(blockers); truncatedTargets=List.copyOf(truncatedTargets);
    }
    public boolean executable() { return blockers.isEmpty() && complete && !stale && !repairRequired && !irreversible && !requiresConfirmation(); }
    public boolean requiresConfirmation() {
        return risks.contains(DemolitionRisk.UNCONFIRMED) || risks.contains(DemolitionRisk.CONTAINER_CONTENTS_PRESENT)
                || risks.contains(DemolitionRisk.CHAIN_TRUNCATED);
    }
}
