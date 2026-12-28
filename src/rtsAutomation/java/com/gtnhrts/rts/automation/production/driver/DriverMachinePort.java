package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/**
 * Neutral driver-side machine seam. A host adapter composes P066 actions, P067 collect/release
 * gate, P068 claims and P070/P071/P072 IO into advance/collect; ProductionDriverImpl never touches
 * a machine/world directly.
 */
public interface DriverMachinePort extends MachineRunPort {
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
