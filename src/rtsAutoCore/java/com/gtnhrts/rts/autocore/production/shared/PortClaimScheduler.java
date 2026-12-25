package com.gtnhrts.rts.autocore.production.shared;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.PortScheduler;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure C05 PortScheduler over explicit shared groups and a deterministic claim ledger.
 * No world reads, threads, wall clock, persistence or adjacency inference. Busy/revision
 * outcomes return Optional.empty and expose a stable RTS-EXEC reason via waitReason(); only
 * illegal state transitions or invalid registration inputs throw Rejection.
 */
public final class PortClaimScheduler implements PortScheduler {
    private final SharedGroupRegistry registry;
    private final ClaimLedger ledger = new ClaimLedger();
    private final SharedInputMerger inputMerger = new SharedInputMerger();
    private final SharedOutputCoordinator outputs = new SharedOutputCoordinator();
    private final SharedEnergyGate energy = new SharedEnergyGate();
    private long currentRevision;
    private long currentTick;
    private boolean topologyStale;
    private final TreeSet<String> unconfirmedClaims = new TreeSet<>();

    private record Probe(boolean ok, String reason, PortClaim existing, SharedGroup group, TreeSet<String> ports) {
        static Probe rejected(String reason) {
            return new Probe(false, reason, null, null, null);
        }
    }

    public PortClaimScheduler(SharedGroupRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.currentRevision = registry.topologyRevision();
    }

    public static PortClaimScheduler from(List<SharedGroup> groups, long topologyRevision) {
        return new PortClaimScheduler(new SharedGroupRegistry(groups, topologyRevision));
    }

    public SharedGroupRegistry registry() {
        return registry;
    }

    public ClaimLedger ledger() {
        return ledger;
    }

    public SharedInputMerger inputMerger() {
        return inputMerger;
    }

    public SharedOutputCoordinator outputs() {
        return outputs;
    }

    public SharedEnergyGate energy() {
        return energy;
    }

    /** Explicit logical tick for newly acquired claims; never used as a timeout baseline. */
    public synchronized void observeTick(long tick) {
        if (tick < currentTick) {
            throw new IllegalArgumentException("tick must not move backwards");
        }
        currentTick = tick;
    }

    public synchronized long currentTick() {
        return currentTick;
    }

    public synchronized long currentRevision() {
        return currentRevision;
    }

    public synchronized boolean topologyStale() {
        return topologyStale;
    }

    @Override
    public synchronized Optional<PortClaim> tryAcquire(String orderId, int stageIndex, String groupId, Set<String> ports,
            ClaimKind kind) {
        TreeSet<String> requested = validateRequest(orderId, stageIndex, groupId, ports, kind);
        Probe probe = evaluate(orderId, stageIndex, groupId, requested, kind);
        if (!probe.ok()) {
            return Optional.empty();
        }
        if (probe.existing() != null) {
            return Optional.of(probe.existing());
        }
        SharedGroup group = probe.group();
        PortClaim reserved = ledger.reserve(orderId, stageIndex, group, kind, requested, currentTick);
        if (group.kind() == SharedKind.OUTPUT_ITEM || group.kind() == SharedKind.OUTPUT_FLUID) {
            outputs.claim(group, reserved);
        }
        PortClaim held = ledger.hold(reserved.claimId());
        return Optional.of(held);
    }

    @Override
    public synchronized void beginRelease(String claimId) {
        PortClaim claim = ledger.find(claimId).orElseThrow(
                () -> new SharedGroupRegistry.Rejection("RTS-EXEC-030", "unknown claim"));
        if (claim.state() != ClaimState.HELD && claim.state() != ClaimState.RESERVED) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-030", "claim is not releasable from state " + claim.state());
        }
        SharedGroup group = registry.require(claim.groupId());
        if (isOutput(group) && !outputs.canRelease(claim.claimId())) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-013", "shared output not collected/confirmed empty");
        }
        ledger.beginRelease(claimId);
    }

    @Override
    public synchronized void confirmReleased(String claimId) {
        PortClaim claim = ledger.find(claimId).orElseThrow(
                () -> new SharedGroupRegistry.Rejection("RTS-EXEC-030", "unknown claim"));
        if (claim.state() != ClaimState.RELEASING) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-030", "claim is not RELEASING");
        }
        SharedGroup group = registry.require(claim.groupId());
        if (isOutput(group) && !outputs.canRelease(claimId)) {
            throw new SharedGroupRegistry.Rejection("RTS-EXEC-013", "shared output not collected/confirmed empty");
        }
        ledger.confirmReleased(claimId);
        if (isOutput(group)) {
            outputs.release(claimId);
        }
        unconfirmedClaims.remove(claimId);
    }

    public synchronized Set<String> occupiedPorts() {
        TreeSet<String> occupied = new TreeSet<>();
        for (PortClaim claim : ledger.active()) {
            SharedGroup group = registry.find(claim.groupId()).orElse(null);
            if (group != null && group.kind() != SharedKind.ENERGY) {
                occupied.addAll(claim.ports());
            }
        }
        return Collections.unmodifiableSet(occupied);
    }

    /** Active claims in a group (RESERVED/HELD/RELEASING), sorted by deterministic claim id. */
    public synchronized List<PortClaim> heldBy(String groupId) {
        return ledger.heldBy(groupId);
    }

    public synchronized boolean canDispatch(String orderId, int stageIndex, String groupId, Set<String> ports,
            ClaimKind kind) {
        return waitReason(orderId, stageIndex, groupId, ports, kind).isEmpty();
    }

    /** Empty iff dispatchable/idempotent retry; otherwise RTS-EXEC-code:reason. Read-only. */
    public synchronized String waitReason(String orderId, int stageIndex, String groupId, Set<String> ports,
            ClaimKind kind) {
        TreeSet<String> requested = validateRequest(orderId, stageIndex, groupId, ports, kind);
        return evaluate(orderId, stageIndex, groupId, requested, kind).reason();
    }

    /**
     * Reads a new explicit topology revision. A change makes existing occupancy evidence
     * stale and blocks new claims until reconcile() with a reread confirmation.
     */
    public synchronized boolean observeTopologyRevision(long revision) {
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (revision == currentRevision) {
            return false;
        }
        currentRevision = revision;
        topologyStale = true;
        return true;
    }

    /**
     * Caller supplies the explicit reread revision and the active claim ids still observed.
     * Every other active claim remains held/blocking and is marked unconfirmed (never
     * replayed or dropped). acquiredTick is not consulted for timeout or eviction.
     */
    public synchronized void reconcile(long observedRevision, Set<String> confirmedStillHeldClaimIds) {
        if (observedRevision < 0) {
            throw new IllegalArgumentException("observedRevision must be >= 0");
        }
        Objects.requireNonNull(confirmedStillHeldClaimIds, "confirmedStillHeldClaimIds");
        for (String id : confirmedStillHeldClaimIds) {
            PortClaim claim = ledger.find(id).orElseThrow(
                    () -> new SharedGroupRegistry.Rejection("RTS-EXEC-030", "confirmed unknown claim"));
            if (claim.state() == ClaimState.RELEASED) {
                throw new SharedGroupRegistry.Rejection("RTS-EXEC-030", "confirmed claim is already RELEASED");
            }
        }
        currentRevision = observedRevision;
        topologyStale = false;
        unconfirmedClaims.clear();
        for (PortClaim claim : ledger.active()) {
            if (!confirmedStillHeldClaimIds.contains(claim.claimId())) {
                unconfirmedClaims.add(claim.claimId());
            }
        }
    }

    public synchronized Set<String> unconfirmedClaimIds() {
        return Collections.unmodifiableSet(new TreeSet<>(unconfirmedClaims));
    }

    private Probe evaluate(String orderId, int stageIndex, String groupId, TreeSet<String> ports, ClaimKind kind) {
        Optional<SharedGroup> found = registry.find(groupId);
        if (found.isEmpty()) {
            return Probe.rejected("RTS-EXEC-007:unknown-group");
        }
        SharedGroup group = found.get();
        boolean energyGroup = group.kind() == SharedKind.ENERGY;
        if (ports.isEmpty() && !energyGroup) {
            return Probe.rejected("RTS-EXEC-007:no-explicit-ports");
        }
        if (!group.ports().containsAll(ports)) {
            return Probe.rejected("RTS-EXEC-007:port-not-in-explicit-group");
        }
        if (topologyStale) {
            return Probe.rejected("RTS-EXEC-007:topology-revision-stale");
        }
        Optional<PortClaim> existing = ledger.findByLogicalKey(orderId, stageIndex, groupId);
        if (existing.isPresent()) {
            PortClaim claim = existing.get();
            if (claim.state() == ClaimState.RELEASED) {
                return Probe.rejected("RTS-EXEC-030:claim-already-released");
            }
            if (!claim.ports().equals(ports) || claim.kind() != kind) {
                return Probe.rejected("RTS-EXEC-030:claim-key-mismatch");
            }
            if (unconfirmedClaims.contains(claim.claimId())) {
                return Probe.rejected("RTS-EXEC-008:unconfirmed-occupancy");
            }
            return new Probe(true, "", claim, group, ports);
        }
        if (isOutput(group)) {
            OutputOwner owner = new OutputOwner(orderId, stageIndex,
                    ClaimLedger.claimIdFor(orderId, stageIndex, groupId, kind, ports));
            if (!outputs.canClaim(group, ports, owner)) {
                return Probe.rejected("RTS-EXEC-012:output-ownership");
            }
        }
        int activeInGroup = 0;
        for (PortClaim active : ledger.active()) {
            if (active.groupId().equals(groupId)) {
                activeInGroup++;
            }
        }
        if (energyGroup) {
            if (!energy.allows(group, activeInGroup)) {
                return Probe.rejected("RTS-EXEC-006:energy-capacity");
            }
        } else if (activeInGroup >= group.capacity()) {
            return Probe.rejected("RTS-EXEC-006:group-capacity");
        }

        for (PortClaim active : ledger.active()) {
            if (energyGroup && active.groupId().equals(groupId)) {
                continue;
            }
            boolean overlap = false;
            for (String port : active.ports()) {
                if (ports.contains(port)) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) {
                continue;
            }
            SharedGroup other = registry.find(active.groupId()).orElse(null);
            if (energyGroup && other != null && other.kind() == SharedKind.ENERGY) {
                continue;
            }
            if (unconfirmedClaims.contains(active.claimId())) {
                return Probe.rejected("RTS-EXEC-008:unconfirmed-occupancy");
            }
            if (isFluid(group) && other != null && isFluid(other)
                    && !Objects.equals(group.fluidKeyOrNull(), other.fluidKeyOrNull())) {
                return Probe.rejected("RTS-EXEC-006:fluid-conflict");
            }
            return Probe.rejected("RTS-EXEC-006:port-busy");
        }
        return new Probe(true, "", null, group, ports);
    }

    private static boolean isOutput(SharedGroup group) {
        return group.kind() == SharedKind.OUTPUT_ITEM || group.kind() == SharedKind.OUTPUT_FLUID;
    }

    private static boolean isFluid(SharedGroup group) {
        return group.kind() == SharedKind.INPUT_FLUID || group.kind() == SharedKind.OUTPUT_FLUID
                || group.kind() == SharedKind.SHARED_TANK;
    }

    private static TreeSet<String> validateRequest(String orderId, int stageIndex, String groupId, Set<String> ports,
            ClaimKind kind) {
        requireText(orderId, "orderId");
        if (stageIndex < 0) {
            throw new IllegalArgumentException("stageIndex must be >= 0");
        }
        requireText(groupId, "groupId");
        Objects.requireNonNull(ports, "ports");
        Objects.requireNonNull(kind, "kind");
        TreeSet<String> requested = new TreeSet<>();
        for (String port : ports) {
            requireText(port, "port");
            requested.add(port);
        }
        return requested;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
