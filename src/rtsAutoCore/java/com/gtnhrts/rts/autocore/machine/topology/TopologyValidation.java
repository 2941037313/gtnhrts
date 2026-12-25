package com.gtnhrts.rts.autocore.machine.topology;

import com.gtnhrts.rts.api.machine.PortId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Validation result; quarantined ids are excluded from default planning but remain visible as unknown. */
public record TopologyValidation(
        List<TopologyIssue> issues,
        Set<PortId> quarantinedPorts,
        Set<String> quarantinedGroups) {
    public TopologyValidation {
        if (issues == null || quarantinedPorts == null || quarantinedGroups == null) {
            throw new IllegalArgumentException("validation fields");
        }
        List<TopologyIssue> issueCopy = new ArrayList<>();
        for (TopologyIssue issue : issues) issueCopy.add(Objects.requireNonNull(issue, "issue"));
        issueCopy.sort(TopologyRules.ISSUE_ORDER);
        issues = List.copyOf(issueCopy);
        LinkedHashSet<PortId> ports = new LinkedHashSet<>();
        for (PortId port : quarantinedPorts) ports.add(Objects.requireNonNull(port, "port"));
        quarantinedPorts = java.util.Collections.unmodifiableSet(ports);
        LinkedHashSet<String> groups = new LinkedHashSet<>();
        for (String group : quarantinedGroups) {
            if (group == null || group.isBlank()) throw new IllegalArgumentException("group id");
            groups.add(group);
        }
        quarantinedGroups = java.util.Collections.unmodifiableSet(groups);
    }

    public boolean valid() {
        return issues.isEmpty();
    }

    public boolean eligible(PortId port) {
        return port != null && !quarantinedPorts.contains(port);
    }

    public boolean groupEligible(String groupId) {
        return groupId != null && !quarantinedGroups.contains(groupId);
    }
}
