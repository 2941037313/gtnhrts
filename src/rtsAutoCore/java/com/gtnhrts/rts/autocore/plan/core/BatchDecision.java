package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.PortId;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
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

/** Immutable batch decision supplied by the default planner or an injected P058 planner. */
public record BatchDecision(
        boolean feasible,
        String rejectReason,
        String code,
        int batches,
        int yieldPerBatch,
        int surplus,
        boolean slotFit,
        List<BatchShard> shards,
        Map<ResourceKey, Integer> perBatchConsumed,
        Map<ResourceKey, Integer> guaranteedPerBatch,
        Map<ResourceKey, Integer> chancedPerBatch,
        List<ItemKey> tools,
        int toolUsesPerBatch,
        int totalToolUses,
        Set<StageFlag> flags,
        Set<PortId> requiredPorts,
        List<BatchChain> chains,
        List<PlanDiagnostic> diagnostics) {

    private static final Set<String> BATCH_CODES = Set.of(
            "RTS-PLAN-002", "RTS-PLAN-005", "RTS-PLAN-010", "RTS-PLAN-016");

    public BatchDecision {
        if (code != null && !BATCH_CODES.contains(code)) {
            throw new IllegalArgumentException("unsupported batch diagnostic code");
        }
        if (batches < 0 || yieldPerBatch < 0 || surplus < 0 || toolUsesPerBatch < 0
                || totalToolUses < 0) {
            throw new IllegalArgumentException("counts/amounts must be >= 0");
        }
        if (feasible) {
            if (rejectReason != null || code != null || batches <= 0 || yieldPerBatch <= 0
                    || !slotFit) {
                throw new IllegalArgumentException("feasible decision needs positive batches/yield/slotFit");
            }
        } else if (rejectReason == null || rejectReason.isBlank()) {
            throw new IllegalArgumentException("infeasible decision needs a rejectReason");
        }
        List<BatchShard> shardCopy = new ArrayList<>();
        for (BatchShard shard : Objects.requireNonNull(shards, "shards")) {
            shardCopy.add(Objects.requireNonNull(shard, "shard"));
        }
        shardCopy.sort(Comparator.comparingInt(BatchShard::index));
        for (int i = 0; i < shardCopy.size(); i++) {
            if (shardCopy.get(i).index() != i) {
                throw new IllegalArgumentException("shard indexes must be contiguous from zero");
            }
        }
        if (feasible && shardCopy.isEmpty()) {
            throw new IllegalArgumentException("feasible decision needs at least one shard");
        }
        shards = Collections.unmodifiableList(shardCopy);
        perBatchConsumed = copyAmounts(perBatchConsumed, "perBatchConsumed");
        guaranteedPerBatch = copyAmounts(guaranteedPerBatch, "guaranteedPerBatch");
        chancedPerBatch = copyAmounts(chancedPerBatch, "chancedPerBatch");
        List<ItemKey> toolCopy = new ArrayList<>();
        for (ItemKey tool : Objects.requireNonNull(tools, "tools")) {
            toolCopy.add(Objects.requireNonNull(tool, "tool"));
        }
        toolCopy.sort(Comparator.comparing(ItemKey::canonical));
        tools = Collections.unmodifiableList(dedupeItems(toolCopy));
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
        for (BatchChain chain : chainCopy) {
            if (chain.toShard() >= Math.max(1, shardCopy.size())) {
                throw new IllegalArgumentException("chain references unknown shard");
            }
        }
        chains = Collections.unmodifiableList(chainCopy);
        diagnostics = PlanCoreDiagnostics.distinctSorted(
                Objects.requireNonNull(diagnostics, "diagnostics"));
    }

    public static BatchDecision rejected(String reason, String code,
            List<PlanDiagnostic> diagnostics) {
        return new BatchDecision(false, reason, code, 0, 0, 0, false, List.of(), Map.of(),
                Map.of(), Map.of(), List.of(), 0, 0, Set.of(), Set.of(), List.of(),
                diagnostics == null ? List.of() : diagnostics);
    }

    public static BatchDecision feasible(int batches, int yieldPerBatch, int surplus,
            boolean slotFit, List<BatchShard> shards, Map<ResourceKey, Integer> perBatchConsumed,
            Map<ResourceKey, Integer> guaranteedPerBatch, Map<ResourceKey, Integer> chancedPerBatch,
            List<ItemKey> tools, int toolUsesPerBatch, int totalToolUses, Set<StageFlag> flags,
            Set<PortId> requiredPorts, List<BatchChain> chains, List<PlanDiagnostic> diagnostics) {
        return new BatchDecision(true, null, null, batches, yieldPerBatch, surplus, slotFit,
                shards, perBatchConsumed, guaranteedPerBatch, chancedPerBatch, tools,
                toolUsesPerBatch, totalToolUses, flags, requiredPorts, chains, diagnostics);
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
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static List<ItemKey> dedupeItems(List<ItemKey> sorted) {
        List<ItemKey> unique = new ArrayList<>();
        for (ItemKey item : sorted) {
            if (unique.isEmpty() || !unique.get(unique.size() - 1).equals(item)) {
                unique.add(item);
            }
        }
        return unique;
    }
}
