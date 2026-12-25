package com.gtnhrts.rts.autocore.machine.topology;

import com.gtnhrts.rts.api.machine.PortTopology;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable scanner output; completeness false means partial/unknown and blocks default planning. */
public record TopologySnapshot(
        PortTopology topology,
        long worldRevision,
        long observedAtTick,
        List<TopologyIssue> issues,
        boolean complete) {
    public TopologySnapshot {
        if (topology == null) throw new IllegalArgumentException("topology");
        if (worldRevision < 0L || observedAtTick < 0L) throw new IllegalArgumentException("revision/tick");
        if (issues == null) throw new IllegalArgumentException("issues");
        List<TopologyIssue> copy = new ArrayList<>();
        for (TopologyIssue issue : issues) copy.add(Objects.requireNonNull(issue, "issue"));
        copy.sort(TopologyRules.ISSUE_ORDER);
        issues = List.copyOf(copy);
    }

    public String topologyId() {
        return topology.topologyId();
    }

    public long revision() {
        return topology.revision();
    }

    public TopologyValidation validation() {
        return TopologyRules.validate(topology);
    }

    /** Only complete snapshots with no conflict/invalid/unknown issue are default-plan eligible. */
    public boolean planSafe() {
        if (!complete) return false;
        for (TopologyIssue issue : issues) {
            if (!issue.code().equals(TopologyCodes.DUPLICATE)) return false;
        }
        return TopologyRules.validate(topology).valid();
    }
}
