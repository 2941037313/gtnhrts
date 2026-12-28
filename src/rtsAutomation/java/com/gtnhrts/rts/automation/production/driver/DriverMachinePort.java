package com.gtnhrts.rts.automation.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/**
 * Neutral driver-side machine seam. A host adapter composes P066 actions, P067 collect/release
 * gate, P068 claims and P070/P071/P072 IO into advance/collect; ProductionDriverImpl never touches
 * a machine/world directly.
 */
public interface DriverMachinePort extends MachineRunPort {
    /** Advance in-flight machine one bounded step; returns updated run or null for a failed bridge. */
    MachineRun advance(MachineRun run, long tick);
    /** Outstanding external requests (AE2/LP etc.) for truthful CancelReport; host supplied. */
    default List<String> outstandingOrders(String orderId) { return List.of(); }
    /** Stable ids of claims already released before cancellation; never used to release anew. */
    default List<String> releasedClaims(String orderId) { return List.of(); }
}
