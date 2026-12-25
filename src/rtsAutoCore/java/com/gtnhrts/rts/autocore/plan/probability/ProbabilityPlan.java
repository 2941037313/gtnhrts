package com.gtnhrts.rts.autocore.plan.probability;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Immutable probability/guaranteed plan; infeasible plans carry no consumed or output claims. */
public record ProbabilityPlan(boolean feasible, int stageIndex, Map<ResourceKey, Integer> consumed,
        Map<ResourceKey, Integer> guaranteedOutputs, Map<ResourceKey, Integer> chancedOutputs,
        List<ToolProvision> tools, FuelProvision fuel, Set<StageFlag> flags,
        List<PlanDiagnostic> diagnostics, String statusCode) {
    public ProbabilityPlan {
        if (stageIndex < 0) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": stageIndex must be >= 0");
        consumed = resourceMap(consumed, "consumed");
        guaranteedOutputs = resourceMap(guaranteedOutputs, "guaranteedOutputs");
        chancedOutputs = resourceMap(chancedOutputs, "chancedOutputs");
        if (tools == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": tools required");
        List<ToolProvision> toolCopy = new ArrayList<>();
        for (ToolProvision tool : tools) {
            if (tool == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": null tool provision");
            toolCopy.add(tool);
        }
        toolCopy.sort(Comparator.comparing((ToolProvision t) -> t.tool().canonical())
                .thenComparingInt(ToolProvision::totalUses).thenComparingInt(ToolProvision::availableUses));
        tools = List.copyOf(toolCopy);
        fuel = fuel == null ? FuelProvision.none() : fuel;
        if (flags == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": flags required");
        EnumSet<StageFlag> flagCopy = EnumSet.noneOf(StageFlag.class);
        for (StageFlag flag : flags)
            if (flag == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": null flag");
            else flagCopy.add(flag);
        flags = Collections.unmodifiableSet(flagCopy);
        diagnostics = ProbabilityCodes.sorted(Objects.requireNonNull(diagnostics, "diagnostics"));
        statusCode = statusCode == null ? "" : statusCode;
        if (!statusCode.isEmpty() && !ProbabilityCodes.isAllowed(statusCode))
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": unknown statusCode " + statusCode);
        boolean hasError = diagnostics.stream().anyMatch(d -> d.severity() == PlanSeverity.ERROR);
        if (feasible && hasError)
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": feasible plan has ERROR diagnostic");
        if (!feasible) {
            if (!hasError) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": infeasible plan needs ERROR");
            if (!consumed.isEmpty() || !guaranteedOutputs.isEmpty() || !chancedOutputs.isEmpty())
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": infeasible plan must not claim materials/outputs");
            if (statusCode.isEmpty())
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": infeasible plan needs statusCode");
        }
        if (!Collections.disjoint(guaranteedOutputs.keySet(), chancedOutputs.keySet()))
            throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": guaranteed and chanced outputs must be disjoint");
    }
    private static Map<ResourceKey, Integer> resourceMap(Map<ResourceKey, Integer> source, String name) {
        if (source == null) throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": " + name + " required");
        TreeMap<ResourceKey, Integer> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, Integer> e : source.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0)
                throw new IllegalArgumentException(ProbabilityCodes.UNSUPPORTED + ": invalid " + name + " entry");
            sorted.put(e.getKey(), e.getValue());
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
