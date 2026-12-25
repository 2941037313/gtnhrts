package com.gtnhrts.rts.automation.machine.topology;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.machine.StationId;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.machine.topology.TopologyCodes;
import com.gtnhrts.rts.autocore.machine.topology.TopologyIssue;
import com.gtnhrts.rts.autocore.machine.topology.TopologyRules;
import com.gtnhrts.rts.autocore.machine.topology.TopologySnapshot;
import com.gtnhrts.rts.autocore.machine.topology.TopologyValidation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Read-only budgeted scanner over a supplied explicit source. No adjacency sharing inference and no
 * world/container access; missing/cancelled/budget-limited input is a partial snapshot, never empty.
 */
public final class TopologyScanner {
    @FunctionalInterface
    public interface Source {
        SourceResult read(long worldRevision, long tick);
    }

    public record SourceResult(PortTopology topology, List<TopologyIssue> issues,
            boolean complete, boolean cancelled) {
        public SourceResult {
            if (issues == null) throw new IllegalArgumentException("issues");
            List<TopologyIssue> copy = new ArrayList<>();
            for (TopologyIssue issue : issues) copy.add(java.util.Objects.requireNonNull(issue, "issue"));
            issues = List.copyOf(copy);
        }
    }

    private final String topologyId;
    private final Source source;
    private TopologySnapshot latest;
    private long revision;
    private long lastWorldRevision = -1L;

    public TopologyScanner(String topologyId, Source source) {
        if (topologyId == null || topologyId.isBlank() || source == null) throw new IllegalArgumentException("scanner input");
        this.topologyId = topologyId;
        this.source = source;
    }

    public synchronized Optional<TopologySnapshot> latest() {
        return Optional.ofNullable(latest);
    }

    public synchronized long revision() {
        return revision;
    }

    public synchronized TopologySnapshot scan(long worldRevision, long tick, int maxPorts) {
        if (worldRevision < 0L || tick < 0L || maxPorts <= 0) throw new IllegalArgumentException("scan budget/revision");
        SourceResult result;
        try {
            result = source.read(worldRevision, tick);
        } catch (RuntimeException failure) {
            result = null;
        }
        List<TopologyIssue> issues = new ArrayList<>();
        boolean failed = result == null || result.topology() == null;
        boolean cancelled = result != null && result.cancelled();
        boolean completeInput = result != null && result.complete() && !cancelled;
        if (result != null) issues.addAll(result.issues());
        PortTopology raw = result == null || result.topology() == null
                ? unknownTopology(worldRevision, tick) : result.topology();
        for (PortTopology candidate : List.of(raw)) {
            if (candidate == null) throw new IllegalArgumentException("topology");
        }
        issues.addAll(TopologyRules.validate(raw).issues());
        boolean truncated = raw.ports().size() > maxPorts;
        PortTopology bounded = truncated ? limit(raw, maxPorts) : raw;
        if (truncated) issues.add(new TopologyIssue(TopologyCodes.PARTIAL, null, null, "truncated"));
        if (failed) issues.add(new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "sourceUnavailable"));
        else {
            if (cancelled) issues.add(new TopologyIssue(TopologyCodes.PARTIAL, null, null, "cancelled"));
            else if (!completeInput) issues.add(new TopologyIssue(TopologyCodes.PARTIAL, null, null, "partialCoverage"));
            if (raw.observation().confidence() == Confidence.UNKNOWN) {
                issues.add(new TopologyIssue(TopologyCodes.UNKNOWN, null, null, "observationUnknown"));
            }
        }
        boolean contentChanged = latest == null || lastWorldRevision != worldRevision
                || !contentEquals(latest.topology(), bounded);
        long next = revision;
        if (latest == null) next = 1L;
        else if (contentChanged) next = revision + 1L;
        Observation observation = failed
                ? new Observation(tick, worldRevision, "topology.scanner", Confidence.UNKNOWN)
                : new Observation(tick, worldRevision, raw.observation().source(), raw.observation().confidence());
        PortTopology stamped = new PortTopology(topologyId, next, bounded.ports(), bounded.attachments(),
                bounded.groups(), observation);
        issues.addAll(TopologyRules.validate(stamped).issues());
        boolean complete = !failed && completeInput && !truncated
                && stamped.observation().confidence() != Confidence.UNKNOWN;
        TopologySnapshot snapshot = new TopologySnapshot(stamped, worldRevision, tick, dedupe(issues), complete);
        // Completeness changes (for example the same topology became UNKNOWN) also advances revision.
        if (latest != null && contentChanged == false && latest.complete() != complete) {
            next = revision + 1L;
            stamped = new PortTopology(topologyId, next, bounded.ports(), bounded.attachments(),
                    bounded.groups(), observation);
            snapshot = new TopologySnapshot(stamped, worldRevision, tick, dedupe(issues), complete);
        }
        revision = next;
        lastWorldRevision = worldRevision;
        latest = snapshot;
        return snapshot;
    }

    private PortTopology unknownTopology(long worldRevision, long tick) {
        return new PortTopology(topologyId, 0L, List.of(), Map.of(), List.of(),
                new Observation(tick, worldRevision, "topology.scanner", Confidence.UNKNOWN));
    }

    private static PortTopology limit(PortTopology raw, int maxPorts) {
        Set<PortId> kept = new LinkedHashSet<>();
        List<com.gtnhrts.rts.api.machine.PortRef> ports = new ArrayList<>();
        for (com.gtnhrts.rts.api.machine.PortRef port : raw.ports()) {
            if (ports.size() >= maxPorts) break;
            if (kept.add(port.id())) ports.add(port);
        }
        Map<StationId, Set<PortId>> attachments = new LinkedHashMap<>();
        for (Map.Entry<StationId, Set<PortId>> entry : raw.attachments().entrySet()) {
            LinkedHashSet<PortId> only = new LinkedHashSet<>();
            for (PortId id : entry.getValue()) if (kept.contains(id)) only.add(id);
            attachments.put(entry.getKey(), only);
        }
        List<com.gtnhrts.rts.api.machine.SharedPortGroup> groups = new ArrayList<>();
        for (com.gtnhrts.rts.api.machine.SharedPortGroup group : raw.groups()) {
            if (kept.containsAll(group.sharedInputs()) && kept.containsAll(group.sharedOutputs())
                    && kept.containsAll(group.sharedEnergy())) groups.add(group);
        }
        return new PortTopology(raw.topologyId(), raw.revision(), ports, attachments, groups, raw.observation());
    }

    private static boolean contentEquals(PortTopology left, PortTopology right) {
        return left.ports().equals(right.ports()) && left.attachments().equals(right.attachments())
                && left.groups().equals(right.groups());
    }

    private static List<TopologyIssue> dedupe(List<TopologyIssue> issues) {
        return List.copyOf(new LinkedHashSet<>(issues));
    }
}
