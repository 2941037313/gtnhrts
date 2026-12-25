package com.gtnhrts.rts.architect.build.remove;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.DemolitionTarget;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.archcore.safety.DemolitionImpact;
import com.gtnhrts.rts.archcore.safety.DemolitionRisk;
import com.gtnhrts.rts.archcore.safety.SafetyVerdict;
import java.util.List;
import java.util.Objects;

/** Safe immutable projection of P086 impact; only positions/counts/enums/keys, never NBT contents/player data. */
public record DemolitionImpactList(String orderId, int dimension, List<DemolitionTarget> targets, List<GridPos> attachments,
        List<GridPos> containers, List<GridPos> usages, List<String> sourceLines, List<ProtectionVerdict> protections,
        List<GridPos> dependents, List<DemolitionRisk> risks, List<SafetyVerdict> blockers, boolean complete,
        boolean stale, boolean truncated, List<GridPos> truncatedTargets, int truncatedCount) {
    public DemolitionImpactList {
        Objects.requireNonNull(orderId); targets = List.copyOf(targets); attachments = List.copyOf(attachments);
        containers = List.copyOf(containers); usages = List.copyOf(usages); sourceLines = List.copyOf(sourceLines);
        protections = List.copyOf(protections); dependents = List.copyOf(dependents); risks = List.copyOf(risks);
        blockers = List.copyOf(blockers); truncatedTargets = List.copyOf(truncatedTargets);
    }
    public static DemolitionImpactList from(DemolitionImpact impact) {
        Objects.requireNonNull(impact);
        return new DemolitionImpactList(impact.orderId(), impact.dimension(), impact.targets(), impact.attachments(), impact.containers(),
                impact.usages(), impact.sourceLines(), impact.protections(), impact.dependents(), impact.risks(), impact.blockers(),
                impact.complete(), impact.stale(), impact.truncated(), impact.truncatedTargets(), impact.truncatedTargets().size());
    }
    /** Explicit host proof flags for container contents/usage/unknown sources; absent proof blocks without guessing. */
    public boolean blocksUnsafe(boolean contentsHandled, boolean usageConfirmed, boolean sourcesReadable) {
        if (!complete && risks.isEmpty()) return true;
        if (!sourcesReadable) return true;
        for (DemolitionRisk r : risks) {
            if (r == DemolitionRisk.CONTAINER_UNKNOWN || r == DemolitionRisk.WORK_UNKNOWN || r == DemolitionRisk.PROTECTION_UNKNOWN || r == DemolitionRisk.WORK_UNKNOWN) return true;
            if (r == DemolitionRisk.CONTAINER_CONTENTS_PRESENT && !contentsHandled) return true;
            if ((r == DemolitionRisk.IN_USE || r == DemolitionRisk.ACTIVE_PROCESS || r == DemolitionRisk.WORK_IN_PROGRESS) && !usageConfirmed) return true;
            if (r == DemolitionRisk.DEPENDENCIES_UNRESOLVED || r == DemolitionRisk.TOOL_UNSAFE) return true;
        }
        return !blockers.isEmpty() && risks.isEmpty();
    }
}
