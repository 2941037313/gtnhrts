package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Explicit shared-output ownership and empty-confirmation ledger. One output group has one
 * OutputOwner at a time; ownership blocks the next stage until all explicit members have
 * collected and every claimed port is confirmed empty at one common topology revision.
 * Empty confirmations are cached per claim/port/revision so repeated polling does not
 * double-count handoff or checks. No world access, persistence or reservation is performed.
 */
public final class SharedOutputCoordinator {

    private static final class Ownership {
        final SharedGroup group;
        final PortClaim claim;
        final OutputOwner owner;
        final Set<String> membersCollected = new LinkedHashSet<>();
        final Map<String, Long> emptyAtRevision = new TreeMap<>();
        int emptyChecks;

        Ownership(SharedGroup group, PortClaim claim, OutputOwner owner) {
            this.group = group;
            this.claim = claim;
            this.owner = owner;
        }
    }

    private final Map<String, Ownership> byClaim = new TreeMap<>();
    private final Map<String, String> byGroup = new TreeMap<>();
    private final Map<String, String> byPort = new TreeMap<>();

    private static void requireOutputGroup(SharedGroup group) {
        Objects.requireNonNull(group, "group");
        if (group.kind() != SharedKind.OUTPUT_ITEM && group.kind() != SharedKind.OUTPUT_FLUID) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-007", "not an OUTPUT_* group");
        }
    }

    private static TreeSet<String> copyPorts(Set<String> ports) {
        Objects.requireNonNull(ports, "ports");
        TreeSet<String> copy = new TreeSet<>();
        for (String port : ports) {
            Objects.requireNonNull(port, "port");
            if (port.isBlank()) {
                throw new IllegalArgumentException("blank output port");
            }
            copy.add(port);
        }
        return copy;
    }

    /** Non-mutating dispatch precheck used by the scheduler before reserving capacity. */
    public synchronized boolean canClaim(SharedGroup group, Set<String> ports, OutputOwner owner) {
        requireOutputGroup(group);
        TreeSet<String> requested = copyPorts(ports);
        Objects.requireNonNull(owner, "owner");
        if (requested.isEmpty() || !group.ports().containsAll(requested)) {
            return false;
        }
        Ownership existing = byClaim.get(owner.claimId());
        if (existing != null) {
            return existing.group.groupId().equals(group.groupId())
                    && existing.owner.equals(owner)
                    && existing.claim.ports().equals(requested);
        }
        if (byGroup.containsKey(group.groupId())) {
            return false;
        }
        for (String port : requested) {
            if (byPort.containsKey(port)) {
                return false;
            }
        }
        return true;
    }

    /** Locks ownership for a claim already reserved/held by the scheduler. */
    public synchronized OutputOwner claim(SharedGroup group, PortClaim claim) {
        requireOutputGroup(group);
        Objects.requireNonNull(claim, "claim");
        if (!claim.groupId().equals(group.groupId())) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "claim belongs to another group");
        }
        TreeSet<String> ports = copyPorts(claim.ports());
        if (ports.isEmpty() || !group.ports().containsAll(ports)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "output claim has no explicit group port");
        }
        OutputOwner owner = new OutputOwner(claim.orderId(), claim.stageIndex(), claim.claimId());
        Ownership existing = byClaim.get(claim.claimId());
        if (existing != null) {
            if (existing.group.groupId().equals(group.groupId()) && existing.owner.equals(owner)
                    && existing.claim.ports().equals(ports)) {
                return existing.owner;
            }
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "output ownership ambiguous");
        }
        if (byGroup.containsKey(group.groupId())) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "output group already owned");
        }
        for (String port : ports) {
            if (byPort.containsKey(port)) {
                throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "output port already owned");
            }
        }
        Ownership ownership = new Ownership(group, claim, owner);
        byClaim.put(claim.claimId(), ownership);
        byGroup.put(group.groupId(), claim.claimId());
        for (String port : ports) {
            byPort.put(port, claim.claimId());
        }
        return owner;
    }

    public synchronized Optional<OutputOwner> ownerOfGroup(String groupId) {
        return ownerOfClaim(groupId == null ? null : byGroup.get(groupId));
    }

    public synchronized Optional<OutputOwner> ownerOfClaim(String claimId) {
        Ownership ownership = claimId == null ? null : byClaim.get(claimId);
        return ownership == null ? Optional.empty() : Optional.of(ownership.owner);
    }

    public synchronized Optional<OutputOwner> ownerOfPort(String port) {
        return ownerOfClaim(port == null ? null : byPort.get(port));
    }

    public synchronized Set<String> ownedPorts() {
        return Collections.unmodifiableSet(new TreeSet<>(byPort.keySet()));
    }

    public synchronized void recordMemberCollected(String claimId, String stationId) {
        Ownership ownership = require(claimId);
        Objects.requireNonNull(stationId, "stationId");
        if (!ownership.group.memberStations().contains(stationId)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-007", "station is not an explicit group member");
        }
        ownership.membersCollected.add(stationId);
    }

    public synchronized List<String> uncollectedMembers(String claimId) {
        Ownership ownership = require(claimId);
        TreeSet<String> missing = new TreeSet<>(ownership.group.memberStations());
        missing.removeAll(ownership.membersCollected);
        return List.copyOf(missing);
    }

    public synchronized boolean allMembersCollected(String claimId) {
        return require(claimId).membersCollected.containsAll(require(claimId).group.memberStations());
    }

    /**
     * Records one explicit empty observation for this claim/port at a topology revision.
     * A repeat for the same port and revision is cached (returns false, no extra check count).
     */
    public synchronized boolean confirmPortEmpty(String claimId, String port, long topologyRevision) {
        Ownership ownership = require(claimId);
        Objects.requireNonNull(port, "port");
        if (!ownership.claim.ports().contains(port)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-013", "port is not part of this output claim");
        }
        if (topologyRevision < 0) {
            throw new IllegalArgumentException("topologyRevision must be >= 0");
        }
        Long previous = ownership.emptyAtRevision.get(port);
        if (previous != null && previous == topologyRevision) {
            return false;
        }
        ownership.emptyAtRevision.put(port, topologyRevision);
        ownership.emptyChecks++;
        return true;
    }

    /** Number of distinct per-port/revision observations recorded for this claim. */
    public synchronized int emptyCheckCount(String claimId) {
        return require(claimId).emptyChecks;
    }

    public synchronized Optional<Long> confirmedEmptyRevision(String claimId) {
        Ownership ownership = require(claimId);
        if (!allEmptyAtOneRevision(ownership)) {
            return Optional.empty();
        }
        return Optional.of(ownership.emptyAtRevision.values().iterator().next());
    }

    private boolean allEmptyAtOneRevision(Ownership ownership) {
        Set<String> ports = ownership.claim.ports();
        if (ports.isEmpty()) {
            return false;
        }
        Long revision = null;
        for (String port : ports) {
            Long observed = ownership.emptyAtRevision.get(port);
            if (observed == null) {
                return false;
            }
            if (revision == null) {
                revision = observed;
            } else if (!revision.equals(observed)) {
                return false;
            }
        }
        return true;
    }

    /** All members collected AND every output port confirmed empty at one common revision. */
    public synchronized boolean canRelease(String claimId) {
        Ownership ownership = require(claimId);
        return ownership.membersCollected.containsAll(ownership.group.memberStations())
                && allEmptyAtOneRevision(ownership);
    }

    /** Removes ownership only after canRelease() is true; callers normally use scheduler.confirmReleased. */
    public synchronized void release(String claimId) {
        Ownership ownership = require(claimId);
        if (!canRelease(claimId)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-013", "outputs not collected/confirmed empty");
        }
        byClaim.remove(claimId);
        byGroup.remove(ownership.group.groupId());
        for (String port : ownership.claim.ports()) {
            byPort.remove(port);
        }
    }

    /**
     * Only this order's increment above its baseline, capped by whole-batch allowance.
     * Observed/baseline/allowance are explicit caller-supplied values; no world read.
     */
    public synchronized long claimable(String claimId, int observed, int baseline, int totalBatches,
            int perBatchAmount) {
        require(claimId);
        if (observed < 0 || baseline < 0 || totalBatches < 0 || perBatchAmount < 0) {
            throw new IllegalArgumentException("observation/baseline/batch values must be >= 0");
        }
        long delta = (long) observed - baseline;
        if (delta <= 0) {
            return 0L;
        }
        long allowance;
        try {
            allowance = Math.multiplyExact((long) totalBatches, perBatchAmount);
        } catch (ArithmeticException overflow) {
            allowance = Long.MAX_VALUE;
        }
        return Math.min(delta, allowance);
    }

    private Ownership require(String claimId) {
        if (claimId == null || !byClaim.containsKey(claimId)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-012", "no output ownership for claim");
        }
        return byClaim.get(claimId);
    }
}
