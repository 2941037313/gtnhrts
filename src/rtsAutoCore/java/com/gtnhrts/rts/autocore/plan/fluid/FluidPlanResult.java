package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Immutable result of the P059 fluid pass; rejected results never carry credited amounts. */
public record FluidPlanResult(
        boolean feasible,
        List<FluidAllocation> allocations,
        List<FluidByproduct> byproducts,
        Map<ResourceKey, Integer> consumedMb,
        Map<ResourceKey, Integer> guaranteedOutputsMb,
        Map<ResourceKey, Integer> chancedOutputsMb,
        Map<ResourceKey, Integer> drainResidueMb,
        Set<PortId> requiredPorts,
        Set<StageFlag> flags,
        List<PlanDiagnostic> diagnostics,
        String statusCode) {

    public FluidPlanResult {
        Objects.requireNonNull(statusCode, "statusCode");
        if (!statusCode.isEmpty() && !List.of(FluidPlanCodes.UNSUPPORTED,
                FluidPlanCodes.MISSING_CAPABILITY, FluidPlanCodes.MISSING_FLUID,
                FluidPlanCodes.QUANTUM, FluidPlanCodes.SHARED_OR_CAPACITY).contains(statusCode)) {
            throw new IllegalArgumentException("statusCode must be a C04 planning code or empty");
        }
        List<FluidAllocation> allocationCopy = new ArrayList<>();
        for (FluidAllocation allocation : Objects.requireNonNull(allocations, "allocations")) {
            allocationCopy.add(Objects.requireNonNull(allocation, "allocation"));
        }
        allocationCopy.sort(Comparator.comparingInt(FluidAllocation::stageIndex)
                .thenComparing(a -> a.fluid().canonical())
                .thenComparingInt(FluidAllocation::requiredMb)
                .thenComparingInt(FluidAllocation::startMb));
        allocations = Collections.unmodifiableList(allocationCopy);
        List<FluidByproduct> byproductCopy = new ArrayList<>();
        for (FluidByproduct byproduct : Objects.requireNonNull(byproducts, "byproducts")) {
            byproductCopy.add(Objects.requireNonNull(byproduct, "byproduct"));
        }
        byproductCopy.sort(Comparator.comparingInt(FluidByproduct::stageIndex)
                .thenComparing(b -> b.fluid().canonical())
                .thenComparing(b -> b.guaranteed() ? 0 : 1)
                .thenComparingInt(FluidByproduct::producedMb));
        byproducts = Collections.unmodifiableList(byproductCopy);
        consumedMb = copyAmounts(consumedMb, "consumedMb");
        guaranteedOutputsMb = copyAmounts(guaranteedOutputsMb, "guaranteedOutputsMb");
        chancedOutputsMb = copyAmounts(chancedOutputsMb, "chancedOutputsMb");
        drainResidueMb = copyAmounts(drainResidueMb, "drainResidueMb");
        List<PortId> portCopy = new ArrayList<>();
        for (PortId port : Objects.requireNonNull(requiredPorts, "requiredPorts")) {
            portCopy.add(Objects.requireNonNull(port, "port"));
        }
        portCopy.sort(Comparator.comparing(PortId::value));
        requiredPorts = Collections.unmodifiableSet(new LinkedHashSet<>(portCopy));
        EnumSet<StageFlag> flagCopy = EnumSet.noneOf(StageFlag.class);
        for (StageFlag flag : Objects.requireNonNull(flags, "flags")) {
            flagCopy.add(Objects.requireNonNull(flag, "flag"));
        }
        flags = Collections.unmodifiableSet(flagCopy);
        List<PlanDiagnostic> diagnosticCopy = new ArrayList<>();
        for (PlanDiagnostic diagnostic : Objects.requireNonNull(diagnostics, "diagnostics")) {
            diagnosticCopy.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        }
        diagnostics = Collections.unmodifiableList(diagnosticCopy);
        if (feasible) {
            if (!statusCode.isEmpty()) {
                throw new IllegalArgumentException("feasible fluid result must not carry statusCode");
            }
        } else {
            if (statusCode.isEmpty()) {
                throw new IllegalArgumentException("rejected fluid result needs a statusCode");
            }
            if (!allocations.isEmpty() || !byproducts.isEmpty() || !consumedMb.isEmpty()
                    || !guaranteedOutputsMb.isEmpty() || !chancedOutputsMb.isEmpty()
                    || !drainResidueMb.isEmpty() || !requiredPorts.isEmpty() || !flags.isEmpty()) {
                throw new IllegalArgumentException(
                        "rejected fluid result must not carry amounts, stages or ports");
            }
        }
    }

    public static FluidPlanResult feasible(List<FluidAllocation> allocations,
            List<FluidByproduct> byproducts, Map<ResourceKey, Integer> consumedMb,
            Map<ResourceKey, Integer> guaranteedOutputsMb,
            Map<ResourceKey, Integer> chancedOutputsMb,
            Map<ResourceKey, Integer> drainResidueMb, Set<PortId> requiredPorts,
            Set<StageFlag> flags, List<PlanDiagnostic> diagnostics) {
        return new FluidPlanResult(true, allocations, byproducts, consumedMb,
                guaranteedOutputsMb, chancedOutputsMb, drainResidueMb, requiredPorts, flags,
                diagnostics, "");
    }

    public static FluidPlanResult rejected(String statusCode, List<PlanDiagnostic> diagnostics) {
        return new FluidPlanResult(false, List.of(), List.of(), Map.of(), Map.of(), Map.of(),
                Map.of(), Set.of(), Set.of(), diagnostics, statusCode);
    }

    private static Map<ResourceKey, Integer> copyAmounts(Map<ResourceKey, Integer> source,
            String name) {
        Objects.requireNonNull(source, name);
        TreeMap<String, ResourceKey> order = new TreeMap<>();
        for (ResourceKey key : source.keySet()) {
            order.put(Objects.requireNonNull(key, name + " key").canonical(), key);
        }
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (ResourceKey key : order.values()) {
            Integer amount = Objects.requireNonNull(source.get(key), name + " amount");
            if (amount < 0) {
                throw new IllegalArgumentException(name + " amounts must be >= 0");
            }
            if (amount > 0) {
                copy.put(key, amount);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
