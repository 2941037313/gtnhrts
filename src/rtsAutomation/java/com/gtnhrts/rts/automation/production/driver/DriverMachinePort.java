package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.shared.SharedInputMerger;
import com.gtnhrts.rts.autocore.production.dispatch.DispatchRequest;
import com.gtnhrts.rts.automation.production.actions.MachineActionExecutor;
import com.gtnhrts.rts.automation.production.actions.MachineActionKind;
import com.gtnhrts.rts.automation.production.actions.MachineActionRequest;
import java.util.*;

/**
 * Neutral driver-side machine seam. A host adapter composes P066 actions, P067 collect/release
 * gate, P068 claims and P070/P071/P072 IO into advance/collect; ProductionDriverImpl never touches
 * a machine/world directly.
 */
public interface DriverMachinePort extends MachineRunPort {
    /** Host-projected C04 stage constraints; default reads the authoritative PlanStage fields. */
    record StageConstraints(Map<ResourceKey, Integer> consumed, Map<ResourceKey, Integer> guaranteedOutputs,
            Map<ResourceKey, Integer> chancedOutputs, Set<String> requiredPorts, Set<StageFlag> flags) {
        public StageConstraints {
            consumed = Map.copyOf(Objects.requireNonNull(consumed, "consumed"));
            guaranteedOutputs = Map.copyOf(Objects.requireNonNull(guaranteedOutputs, "guaranteedOutputs"));
            chancedOutputs = Map.copyOf(Objects.requireNonNull(chancedOutputs, "chancedOutputs"));
            requiredPorts = Set.copyOf(Objects.requireNonNull(requiredPorts, "requiredPorts"));
            flags = Set.copyOf(Objects.requireNonNull(flags, "flags"));
        }
        public static StageConstraints of(PlanStage stage) {
            Objects.requireNonNull(stage, "stage");
            Set<String> ports = new LinkedHashSet<>();
            stage.requiredPorts().forEach(port -> ports.add(port.value()));
            return new StageConstraints(stage.consumed(), stage.guaranteedOutputs(), stage.chancedOutputs(),
                    ports, stage.flags());
        }
    }
    default StageConstraints stageConstraints(PlanStage stage) { return StageConstraints.of(stage); }
    /** Explicit P068 shared group for this stage, supplied by host policy/topology facts. */
    default Optional<SharedGroup> sharedGroup(PlanStage stage) { return Optional.empty(); }
    default ClaimKind claimKind(PlanStage stage) { return ClaimKind.RUN; }
    default Map<String, Integer> observedConsumed(PlanStage stage, MachineRun slice, CollectionResult result) {
        return Map.of();
    }
    default Set<String> confirmedEmptyPorts(MachineRun slice, CollectionResult result) { return Set.of(); }
    /** Host evidence for one physical shared-input merge; absent evidence fails closed. */
    record SharedInputEvidence(String key, List<SharedInputMerger.Contribution> contributions, int availableBefore) {
        public SharedInputEvidence {
            key = key == null ? "" : key;
            contributions = List.copyOf(Objects.requireNonNull(contributions, "contributions"));
        }
    }
    default Optional<SharedInputEvidence> sharedInputEvidence(PlanStage stage, String orderId, int stageIndex) {
        return Optional.empty();
    }
    /** Host-assembled real P067 ReleaseGate input; absent evidence fails closed before any stage completion. */
    default Optional<ReleaseGate.Input> releaseInput(PlanStage stage, MachineRun slice, CollectionResult result, OutputPolicy policy) {
        return Optional.empty();
    }
    /** Real P066 action executor injected by host; null keeps the legacy neutral advance seam. */
    default MachineActionExecutor actionExecutor() { return null; }
    /** Host builds the exact P066 immutable request for this slice action; absent evidence fails closed. */
    default Optional<MachineActionRequest> actionRequest(PlanStage stage, StageRun slice, MachineRun run,
            MachineActionKind kind, String actionId, long tick) { return Optional.empty(); }
    /** Real host-owned HELD claims (LOAD/RUN/COLLECT) copied onto the frozen machine run for P066 preflight. */
    default List<PortClaim> actionClaims(PlanStage stage, String orderId, int stageIndex, String runId, long tick) {
        return List.of();
    }
    /** Host supplies real P078 dispatcher snapshot/request; absent falls back to legacy neutral dispatch. */
    default Optional<DispatchRequest> siteDispatchRequest(PlanStage stage, StageRun slice, Set<String> busy,
            Map<String, Integer> stock, List<PortClaim> heldClaims, long tick) { return Optional.empty(); }
    /** Host fresh AE2 draft for this stage; absent means no AE2 request is needed. */
    default Optional<Ae2Request> ae2Draft(PlanStage stage, ProductionOrder order, long tick) { return Optional.empty(); }
    /** Host fresh LP draft for this stage; absent means no LP order is needed. */
    default Optional<LpOrder> lpDraft(PlanStage stage, ProductionOrder order, long tick) { return Optional.empty(); }
    enum ReplanNeed { NONE, INVENTORY_CHANGED, STATION_CHANGED, PIN_CHANGED, RECIPE_INDEX_CHANGED,
        PROBABILITY_UNDERPRODUCTION, MATERIAL_GAP }
    /** Host-structured fresh trigger evidence; no string/message inference. */
    default ReplanNeed replanNeed(PlanStage stage, ProductionOrder order, long tick) { return ReplanNeed.NONE; }
    /** Stable host event id for one-shot trigger delivery; blank falls back to stage+need identity. */
    default String replanNeedId(PlanStage stage, ProductionOrder order, ReplanNeed need) { return ""; }
    /** C04 batch quantum supplied by the host policy; default one keeps legacy single-slice runs. */
    default int batchQuantum(PlanStage stage) { return 1; }
    /** Host machine slot capacity in batch units; default all stage batches in one slice. */
    default int machineSlotCapacity(PlanStage stage) { return Math.max(1, stage == null ? 1 : stage.batches()); }
    /** Advance in-flight machine one bounded step; returns updated run or null for a failed bridge. */
    MachineRun advance(MachineRun run, long tick);
    /**
     * Pause/emergency safe completion only for an already-touched run. Must never start a new
     * machine action or replay an unconfirmed receipt; host returns the same run if unsafe.
     */
    default MachineRun finishSafely(MachineRun run, long tick) { return run; }
    /** Outstanding external requests (AE2/LP etc.) for truthful CancelReport; host supplied. */
    default List<String> outstandingOrders(String orderId) { return List.of(); }
    /** Stable ids of claims already released before cancellation; never used to release anew. */
    default List<String> releasedClaims(String orderId) { return List.of(); }
}
