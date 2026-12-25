package com.gtnhrts.rts.api.plan;

import java.util.Map;
import java.util.Set;

/** C05 dynamic dispatch and collect port. */
public interface MachineRunPort {
    DispatchDecision dispatch(StageRun stage, Set<String> busyStations, Map<String, Integer> availableStock, long tick);

    CollectionResult collect(MachineRun run, OutputPolicy policy);
}
