package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.machine.PortId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Fluid-only stage input assembled from P057/P058 results; no item/slot arithmetic here. */
public record FluidStageSpec(
        int stageIndex,
        int batches,
        int batchQuantum,
        List<FluidDemand> demands,
        List<FluidOutput> outputs,
        int fluidInCapMb,
        int fluidOutCapMb,
        Set<PortId> fluidPorts,
        Set<PortId> sharedPorts) {

    public FluidStageSpec {
        if (stageIndex < 0 || batches <= 0 || batchQuantum <= 0 || fluidInCapMb < 0
                || fluidOutCapMb < 0) {
            throw new IllegalArgumentException("RTS-PLAN-010 invalid stage dimensions");
        }
        List<FluidDemand> demandCopy = new ArrayList<>();
        for (FluidDemand demand : Objects.requireNonNull(demands, "demands")) {
            demandCopy.add(Objects.requireNonNull(demand, "demand"));
        }
        List<FluidOutput> outputCopy = new ArrayList<>();
        for (FluidOutput output : Objects.requireNonNull(outputs, "outputs")) {
            outputCopy.add(Objects.requireNonNull(output, "output"));
        }
        demands = List.copyOf(demandCopy);
        outputs = List.copyOf(outputCopy);
        fluidPorts = copyPorts(fluidPorts, "fluidPorts");
        sharedPorts = copyPorts(sharedPorts, "sharedPorts");
    }

    private static Set<PortId> copyPorts(Set<PortId> source, String name) {
        Objects.requireNonNull(source, name);
        List<PortId> list = new ArrayList<>();
        for (PortId port : source) {
            list.add(Objects.requireNonNull(port, "port"));
        }
        list.sort(Comparator.comparing(PortId::value));
        return Collections.unmodifiableSet(new LinkedHashSet<>(list));
    }
}
