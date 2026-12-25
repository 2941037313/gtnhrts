package com.gtnhrts.rts.autocore.plan.fluid;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.fluid.FluidContainerKind;
import com.gtnhrts.rts.autocore.fluid.SuperTankState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure fluid planning pass: integer mB, whole-unit start/collection, dual-view annotation
 * validation, worst-case output capacity, residues and shared-port flags. No world access.
 */
public final class FluidPlanPass {

    private FluidPlanPass() {
    }

    public static FluidPlanResult plan(FluidStageSpec spec, Map<ResourceKey, Integer> confirmedStockMb) {
        return plan(spec, confirmedStockMb, List.of(), List.of());
    }

    public static FluidPlanResult plan(FluidStageSpec spec, Map<ResourceKey, Integer> confirmedStockMb,
            List<FluidCarrier> carriers) {
        return plan(spec, confirmedStockMb, carriers, List.of());
    }

    /**
     * Full overload. Carriers/tanks are annotations only; their totals are checked against
     * confirmedStockMb and never added as a second quantity source.
     */
    public static FluidPlanResult plan(FluidStageSpec spec, Map<ResourceKey, Integer> confirmedStockMb,
            List<FluidCarrier> carriers, List<SuperTankState> tanks) {
        if (spec == null || confirmedStockMb == null || carriers == null || tanks == null) {
            throw new IllegalArgumentException("RTS-PLAN-002 null fluid-plan input");
        }
        TreeMap<String, FluidKey> stock = new TreeMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : confirmedStockMb.entrySet()) {
            ResourceKey key = entry.getKey();
            Integer amount = entry.getValue();
            if (!(key instanceof FluidKey fluid) || amount == null || amount < 0) {
                return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY, "mixed_unit_stock",
                        Map.of());
            }
            stock.put(fluid.canonical(), fluid);
        }
        Map<FluidKey, Integer> remaining = new LinkedHashMap<>();
        for (FluidKey fluid : stock.values()) {
            remaining.put(fluid, confirmedStockMb.get(fluid));
        }

        FluidPlanResult annotationFailure = validateAnnotations(spec, carriers, tanks, remaining);
        if (annotationFailure != null) {
            return annotationFailure;
        }

        // Q is frozen at 1 for fluids; an explicitly supplied Q>1 is only tolerated when every
        // demand is divisible by it and can physically fit the announced input capacity.
        int quantum = spec.batchQuantum();
        if (quantum > 1) {
            for (FluidDemand demand : spec.demands()) {
                if (demand.mbPerBatch() % quantum != 0
                        || demand.mbPerBatch() > spec.fluidInCapMb()) {
                    return reject(spec, FluidPlanCodes.QUANTUM, "quantum_incompatible",
                            Map.of("fluid", demand.fluid().canonical(), "quantum", quantum,
                                    "mbPerBatch", demand.mbPerBatch(),
                                    "fluidInCapMb", spec.fluidInCapMb()));
                }
            }
            for (FluidOutput output : spec.outputs()) {
                if (output.mbPerBatch() % quantum != 0) {
                    return reject(spec, FluidPlanCodes.QUANTUM, "quantum_incompatible",
                            Map.of("fluid", output.fluid().canonical(), "quantum", quantum,
                                    "mbPerBatch", output.mbPerBatch(),
                                    "direction", "output"));
                }
            }
        }

        for (FluidDemand demand : spec.demands()) {
            if (demand.carrierKind() == FluidContainerKind.UNKNOWN) {
                return reject(spec, FluidPlanCodes.UNSUPPORTED, "unknown_container",
                        Map.of("fluid", demand.fluid().canonical(), "direction", "input"));
            }
        }
        for (FluidOutput output : spec.outputs()) {
            if (output.carrierKind() == FluidContainerKind.UNKNOWN) {
                return reject(spec, FluidPlanCodes.UNSUPPORTED, "unknown_container",
                        Map.of("fluid", output.fluid().canonical(), "direction", "output"));
            }
        }

        Set<PortId> requiredPorts = new LinkedHashSet<>(spec.fluidPorts());
        boolean sharedActive = false;
        for (PortId port : requiredPorts) {
            if (spec.sharedPorts().contains(port)) {
                sharedActive = true;
                break;
            }
        }
        if (sharedActive) {
            TreeSet<String> fluids = new TreeSet<>();
            for (FluidDemand demand : spec.demands()) {
                fluids.add(demand.fluid().canonical());
            }
            for (FluidOutput output : spec.outputs()) {
                fluids.add(output.fluid().canonical());
            }
            if (fluids.size() > 1) {
                return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY, "shared_fluid_conflict",
                        Map.of("fluids", String.join(",", fluids), "fluidCount", fluids.size()));
            }
        }

        long totalStartMb = 0L;
        List<FluidAllocation> allocations = new ArrayList<>();
        LinkedHashMap<ResourceKey, Integer> consumed = new LinkedHashMap<>();
        LinkedHashMap<ResourceKey, Integer> drainResidue = new LinkedHashMap<>();
        for (FluidDemand demand : spec.demands()) {
            int required;
            int startMb;
            FluidStartRules.Start start;
            try {
                required = multiply(demand.mbPerBatch(), spec.batches());
                start = FluidStartRules.start(required, demand.carrierKind(),
                        demand.containerCapacityMb(), demand.wholeUnitOnly());
                startMb = start.startMb();
            } catch (IllegalArgumentException overflow) {
                return reject(spec, FluidPlanCodes.QUANTUM, "quantity_overflow",
                        Map.of("fluid", demand.fluid().canonical()));
            }
            FluidKey fluid = demand.fluid();
            int available = remaining.getOrDefault(fluid, 0);
            if (available < required) {
                return reject(spec, FluidPlanCodes.MISSING_FLUID, "missing_fluid",
                        Map.of("fluid", fluid.canonical(), "requiredMb", required,
                                "startMb", startMb, "availableMb", available));
            }
            if (available < startMb) {
                // A full tank that can supply the actual mB but lacks one indivisible whole unit
                // is a quantum/start failure; a larger shortfall of whole units is a fluid shortage.
                if (available < demand.containerCapacityMb()) {
                    return reject(spec, FluidPlanCodes.QUANTUM, "whole_unit_shortage",
                            Map.of("fluid", fluid.canonical(), "requiredMb", required,
                                    "startMb", startMb, "availableMb", available,
                                    "unitMb", demand.containerCapacityMb()));
                }
                return reject(spec, FluidPlanCodes.MISSING_FLUID, "missing_fluid",
                        Map.of("fluid", fluid.canonical(), "requiredMb", required,
                                "startMb", startMb, "availableMb", available));
            }
            totalStartMb += startMb;
            if (totalStartMb > spec.fluidInCapMb()) {
                return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY, "input_capacity",
                        Map.of("requiredMb", clamp(totalStartMb),
                                "capacityMb", spec.fluidInCapMb(),
                                "fluid", fluid.canonical()));
            }
            remaining.put(fluid, available - startMb);
            add(consumed, fluid, required);
            if (start.residueMb() > 0) {
                add(drainResidue, fluid, start.residueMb());
            }
            allocations.add(new FluidAllocation(spec.stageIndex(), fluid, required, start.startMb(),
                    required, start.residueMb(), start.wholeUnits(), start.returnedShells(),
                    demand.carrierKind(), demand.containerCapacityMb()));
        }

        long inputResidueMb = 0L;
        for (FluidAllocation allocation : allocations) {
            inputResidueMb += allocation.residueMb();
        }

        long producedWorstMb = 0L;
        List<FluidByproduct> byproducts = new ArrayList<>();
        LinkedHashMap<ResourceKey, Integer> guaranteed = new LinkedHashMap<>();
        LinkedHashMap<ResourceKey, Integer> chanced = new LinkedHashMap<>();
        for (FluidOutput output : spec.outputs()) {
            int produced;
            FluidStartRules.Collect collect;
            try {
                produced = multiply(output.mbPerBatch(), spec.batches());
                collect = FluidStartRules.collect(produced, output.carrierKind(),
                        output.containerCapacityMb());
            } catch (IllegalArgumentException overflow) {
                return reject(spec, FluidPlanCodes.QUANTUM, "quantity_overflow",
                        Map.of("fluid", output.fluid().canonical()));
            }
            producedWorstMb += produced;
            if (output.guaranteed()) {
                add(guaranteed, output.fluid(), collect.collectedMb());
            } else {
                add(chanced, output.fluid(), collect.collectedMb());
            }
            if (collect.residueMb() > 0) {
                add(drainResidue, output.fluid(), collect.residueMb());
            }
            byproducts.add(new FluidByproduct(spec.stageIndex(), output.fluid(), produced,
                    collect.collectedMb(), collect.residueMb(), output.guaranteed(),
                    collect.wholeUnits(), output.carrierKind()));
        }

        long outputLoadMb = producedWorstMb + inputResidueMb;
        if (outputLoadMb > spec.fluidOutCapMb()) {
            return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY, "output_capacity",
                    Map.of("requiredMb", clamp(outputLoadMb),
                            "capacityMb", spec.fluidOutCapMb(),
                            "producedMb", clamp(producedWorstMb),
                            "inputResidueMb", clamp(inputResidueMb)));
        }

        EnumSet<StageFlag> flags = EnumSet.noneOf(StageFlag.class);
        if (!spec.demands().isEmpty() || !spec.outputs().isEmpty()
                || !spec.fluidPorts().isEmpty()) {
            flags.add(StageFlag.FLUID);
        }
        if (sharedActive) {
            flags.add(StageFlag.SHARED_PORT);
        }
        return FluidPlanResult.feasible(allocations, byproducts, consumed, guaranteed,
                chanced, drainResidue, requiredPorts, flags, List.of());
    }

    private static FluidPlanResult validateAnnotations(FluidStageSpec spec,
            List<FluidCarrier> carriers, List<SuperTankState> tanks,
            Map<FluidKey, Integer> stock) {
        if (!carriers.isEmpty()) {
            TreeMap<String, FluidKey> fluidByCanonical = new TreeMap<>();
            LinkedHashMap<FluidKey, Long> carrierAmounts = new LinkedHashMap<>();
            for (FluidCarrier carrier : carriers) {
                Objects.requireNonNull(carrier, "carrier");
                if (carrier.kind() == FluidContainerKind.UNKNOWN) {
                    return reject(spec, FluidPlanCodes.UNSUPPORTED, "unknown_carrier",
                            Map.of("fluid", carrier.fluid() == null ? ""
                                    : carrier.fluid().canonical()));
                }
                if (carrier.containedMb() > 0) {
                    FluidKey fluid = carrier.fluid();
                    if (fluid == null) {
                        throw new IllegalArgumentException(
                                "RTS-PLAN-015 non-empty carrier needs a fluid");
                    }
                    fluidByCanonical.put(fluid.canonical(), fluid);
                    carrierAmounts.merge(fluid, (long) carrier.containedMb(), Long::sum);
                }
            }
            for (FluidKey fluid : stock.keySet()) {
                fluidByCanonical.putIfAbsent(fluid.canonical(), fluid);
            }
            for (FluidKey fluid : fluidByCanonical.values()) {
                long stockAmount = stock.getOrDefault(fluid, 0);
                long carrierAmount = carrierAmounts.getOrDefault(fluid, 0L);
                if (stockAmount != carrierAmount) {
                    return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY,
                            "carrier_stock_mismatch",
                            Map.of("fluid", fluid.canonical(),
                                    "stockMb", clamp(stockAmount),
                                    "carrierMb", clamp(carrierAmount)));
                }
            }
        }
        if (!tanks.isEmpty()) {
            LinkedHashMap<Object, FluidKey> tankFluid = new LinkedHashMap<>();
            LinkedHashMap<FluidKey, Long> tankAmounts = new LinkedHashMap<>();
            for (SuperTankState tank : tanks) {
                Objects.requireNonNull(tank, "tank");
                if (tank.isUnknown() || (tank.fluid() == null && tank.amountMb() > 0)) {
                    return reject(spec, FluidPlanCodes.UNSUPPORTED, "unknown_super_tank",
                            Map.of());
                }
                if (tank.fluid() == null) {
                    continue;
                }
                Object identity = tank.storageId() + "|" + tank.slot().index();
                FluidKey previous = tankFluid.putIfAbsent(identity, tank.fluid());
                if (previous != null && !previous.equals(tank.fluid())) {
                    return reject(spec, FluidPlanCodes.UNSUPPORTED, "mixed_super_tank",
                            Map.of("storageId", tank.storageId().value()));
                }
                tankAmounts.merge(tank.fluid(), tank.amountMb(), Long::sum);
            }
            for (Map.Entry<FluidKey, Long> entry : tankAmounts.entrySet()) {
                int stockAmount = stock.getOrDefault(entry.getKey(), 0);
                if (entry.getValue() > stockAmount) {
                    return reject(spec, FluidPlanCodes.SHARED_OR_CAPACITY,
                            "tank_stock_mismatch",
                            Map.of("fluid", entry.getKey().canonical(),
                                    "stockMb", stockAmount,
                                    "tankMb", clamp(entry.getValue())));
                }
            }
        }
        return null;
    }

    private static FluidPlanResult reject(FluidStageSpec spec, String code, String reason,
            Map<String, Object> extraArgs) {
        LinkedHashMap<String, Object> args = new LinkedHashMap<>();
        args.put("stageIndex", spec.stageIndex());
        args.putAll(extraArgs);
        PlanDiagnostic diagnostic = FluidPlanCodes.diagnostic(code, PlanSeverity.WARN, reason,
                "stage:" + spec.stageIndex(), args);
        return FluidPlanResult.rejected(code, List.of(diagnostic));
    }

    private static int multiply(int left, int right) {
        long value = (long) left * right;
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("RTS-PLAN-010 quantity overflow");
        }
        return (int) value;
    }

    private static void add(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        if (amount <= 0) {
            return;
        }
        long total = (long) map.getOrDefault(key, 0) + amount;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("RTS-PLAN-010 amount overflow");
        }
        map.put(key, (int) total);
    }

    private static int clamp(long value) {
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0L, value);
    }
}
