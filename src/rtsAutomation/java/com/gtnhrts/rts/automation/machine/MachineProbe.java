package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Main-thread, read-only probe seam. Implementations read only already-loaded positions and
 * return a field-wise unknown reading when a field cannot be read.
 */
@FunctionalInterface
public interface MachineProbe {

    ProbeResult probe(BlockPos pos);

    default List<ProbeResult> probeAll(List<BlockPos> targets) {
        Objects.requireNonNull(targets, "targets");
        List<ProbeResult> results = new ArrayList<>(targets.size());
        for (BlockPos target : targets) {
            results.add(Objects.requireNonNull(probe(Objects.requireNonNull(target, "target")),
                    "probe result"));
        }
        return List.copyOf(results);
    }
}
