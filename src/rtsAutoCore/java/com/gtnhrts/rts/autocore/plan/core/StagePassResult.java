package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.StageFlag;
import com.gtnhrts.rts.api.resource.ItemKey;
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

/** Result of probability, tool, fuel and fluid passes for one stage. */
public record StagePassResult(
        boolean feasible,
        String rejectReason,
        String code,
        Map<ResourceKey, Integer> consumed,
        Map<ResourceKey, Integer> guaranteedOutputs,
        Map<ResourceKey, Integer> chancedOutputs,
        Map<ResourceKey, Integer> extraOutputs,
        List<ItemKey> tools,
        int toolUses,
        Set<StageFlag> flags,
        Set<PortId> requiredPorts,
        List<BatchChain> chains,
        List<PlanDiagnostic> diagnostics,
        List<PlanStage> extraStages) {

    private static final Set<String> CODES = Set.of("RTS-PLAN-002", "RTS-PLAN-007",
            "RTS-PLAN-008", "RTS-PLAN-009", "RTS-PLAN-013", "RTS-PLAN-014", "RTS-PLAN-015");

    public StagePassResult {
        if (code != null && !CODES.contains(code)) {
            throw new IllegalArgumentException("unsupported stage diagnostic code");
        }
        if (feasible) {
            if (rejectReason != null || code != null) {
                throw new IllegalArgumentException("feasible stage must not carry rejection");
            }
        } else if (rejectReason == null || rejectReason.isBlank()) {
            throw new IllegalArgumentException("infeasible stage needs rejectReason");
        }
        if (toolUses < 0) {
            throw new IllegalArgumentException("toolUses must be >= 0");
        }
        consumed = copyAmounts(consumed, "consumed");
        guaranteedOutputs = copyAmounts(guaranteedOutputs, "guaranteedOutputs");
        chancedOutputs = copyAmounts(chancedOutputs, "chancedOutputs");
        extraOutputs = copyAmounts(extraOutputs, "extraOutputs");
        List<ItemKey> toolCopy = new ArrayList<>();
        for (ItemKey tool : Objects.requireNonNull(tools, "tools")) {
            toolCopy.add(Objects.requireNonNull(tool, "tool"));
        }
        toolCopy.sort(Comparator.comparing(ItemKey::canonical));
        List<ItemKey> uniqueTools = new ArrayList<>();
        for (ItemKey tool : toolCopy) {
            if (uniqueTools.isEmpty() || !uniqueTools.get(uniqueTools.size() - 1).equals(tool)) {
                uniqueTools.add(tool);
            }
        }
        tools = Collections.unmodifiableList(uniqueTools);
        EnumSet<StageFlag> flagCopy = EnumSet.noneOf(StageFlag.class);
        for (StageFlag flag : Objects.requireNonNull(flags, "flags")) {
            flagCopy.add(Objects.requireNonNull(flag, "flag"));
        }
        flags = Collections.unmodifiableSet(flagCopy);
        List<PortId> portCopy = new ArrayList<>();
        for (PortId port : Objects.requireNonNull(requiredPorts, "requiredPorts")) {
            portCopy.add(Objects.requireNonNull(port, "port"));
        }
        portCopy.sort(Comparator.comparing(PortId::value));
        requiredPorts = Collections.unmodifiableSet(new LinkedHashSet<>(portCopy));
        List<BatchChain> chainCopy = new ArrayList<>();
        for (BatchChain chain : Objects.requireNonNull(chains, "chains")) {
            chainCopy.add(Objects.requireNonNull(chain, "chain"));
        }
        chainCopy.sort(Comparator.comparingInt(BatchChain::fromShard)
                .thenComparingInt(BatchChain::toShard).thenComparing(BatchChain::sharedPort));
        chains = Collections.unmodifiableList(chainCopy);
        diagnostics = PlanCoreDiagnostics.distinctSorted(
                Objects.requireNonNull(diagnostics, "diagnostics"));
        extraStages = List.copyOf(Objects.requireNonNull(extraStages, "extraStages"));
    }

    public static StagePassResult rejected(String reason, String code,
            List<PlanDiagnostic> diagnostics) {
        return new StagePassResult(false, reason, code, Map.of(), Map.of(), Map.of(), Map.of(),
                List.of(), 0, Set.of(), Set.of(), List.of(),
                diagnostics == null ? List.of() : diagnostics, List.of());
    }

    public static StagePassResult feasible(Map<ResourceKey, Integer> consumed,
            Map<ResourceKey, Integer> guaranteedOutputs, Map<ResourceKey, Integer> chancedOutputs,
            Map<ResourceKey, Integer> extraOutputs, List<ItemKey> tools, int toolUses,
            Set<StageFlag> flags, Set<PortId> requiredPorts, List<BatchChain> chains,
            List<PlanDiagnostic> diagnostics, List<PlanStage> extraStages) {
        return new StagePassResult(true, null, null, consumed, guaranteedOutputs, chancedOutputs,
                extraOutputs, tools, toolUses, flags, requiredPorts, chains, diagnostics,
                extraStages);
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
