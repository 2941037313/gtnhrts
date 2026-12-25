package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Mutable solve-local ledger with snapshot/rollback. Stock and produced pools are separate;
 * only guaranteed outputs ever enter the produced pool. No ledger instance is shared.
 */
final class AllocationLedger {

    static final class Lot {
        final int producerStage;
        final ResourceKey resource;
        int remaining;

        Lot(int producerStage, ResourceKey resource, int remaining) {
            this.producerStage = producerStage;
            this.resource = resource;
            this.remaining = remaining;
        }

        Lot copy() {
            return new Lot(producerStage, resource, remaining);
        }
    }

    static final class Held {
        final ResourceKey resource;
        final int amount;
        final int producerStage;

        Held(ResourceKey resource, int amount, int producerStage) {
            this.resource = resource;
            this.amount = amount;
            this.producerStage = producerStage;
        }
    }

    static final class Snapshot {
        private final LinkedHashMap<ResourceKey, Integer> stock;
        private final LinkedHashMap<ResourceKey, Integer> produced;
        private final LinkedHashMap<ResourceKey, Integer> baseUsed;
        private final LinkedHashMap<ResourceKey, Integer> consumedTotal;
        private final List<Lot> lots;
        private final List<PlanStage> stages;
        private final List<PlanEdge> edges;

        private Snapshot(AllocationLedger ledger) {
            this.stock = new LinkedHashMap<>(ledger.stock);
            this.produced = new LinkedHashMap<>(ledger.produced);
            this.baseUsed = new LinkedHashMap<>(ledger.baseUsed);
            this.consumedTotal = new LinkedHashMap<>(ledger.consumedTotal);
            this.lots = new ArrayList<>();
            for (Lot lot : ledger.lots) {
                this.lots.add(lot.copy());
            }
            this.stages = new ArrayList<>(ledger.stages);
            this.edges = new ArrayList<>(ledger.edges);
        }
    }

    private final LinkedHashMap<ResourceKey, Integer> stock = new LinkedHashMap<>();
    private final LinkedHashMap<ResourceKey, Integer> produced = new LinkedHashMap<>();
    private final LinkedHashMap<ResourceKey, Integer> baseUsed = new LinkedHashMap<>();
    private final LinkedHashMap<ResourceKey, Integer> consumedTotal = new LinkedHashMap<>();
    private final List<Lot> lots = new ArrayList<>();
    private final List<PlanStage> stages = new ArrayList<>();
    private final List<PlanEdge> edges = new ArrayList<>();

    AllocationLedger(Map<ResourceKey, Integer> confirmedStock) {
        Objects.requireNonNull(confirmedStock, "confirmedStock");
        TreeMap<String, ResourceKey> order = new TreeMap<>();
        for (ResourceKey key : confirmedStock.keySet()) {
            order.put(Objects.requireNonNull(key, "stock key").canonical(), key);
        }
        for (ResourceKey key : order.values()) {
            int amount = confirmedStock.get(key);
            if (amount > 0) {
                stock.put(key, amount);
            }
        }
    }

    Snapshot snapshot() {
        return new Snapshot(this);
    }

    void restore(Snapshot snapshot) {
        stock.clear();
        stock.putAll(snapshot.stock);
        produced.clear();
        produced.putAll(snapshot.produced);
        baseUsed.clear();
        baseUsed.putAll(snapshot.baseUsed);
        consumedTotal.clear();
        consumedTotal.putAll(snapshot.consumedTotal);
        lots.clear();
        for (Lot lot : snapshot.lots) {
            lots.add(lot.copy());
        }
        stages.clear();
        stages.addAll(snapshot.stages);
        edges.clear();
        edges.addAll(snapshot.edges);
    }

    int takeGoalStock(ResourceKey key, int amount) {
        int available = stock.getOrDefault(key, 0);
        int taken = Math.min(available, amount);
        if (taken > 0) {
            decrement(stock, key, taken);
            addTo(baseUsed, key, taken);
        }
        return taken;
    }

    /**
     * Hold up to max from stock then produced in multiples of quantum. Stock is preferred.
     * A partial non-quantum remainder never participates in the allocation.
     */
    int holdAvailable(ResourceKey key, int max, int quantum, List<Held> holds) {
        if (max <= 0 || quantum <= 0) {
            return 0;
        }
        int limit = (max / quantum) * quantum;
        if (limit <= 0) {
            return 0;
        }
        int totalAvailable = Math.min(limit,
                stock.getOrDefault(key, 0) + produced.getOrDefault(key, 0));
        int totalTake = (totalAvailable / quantum) * quantum;
        if (totalTake <= 0) {
            return 0;
        }
        int taken = 0;
        int fromStock = Math.min(stock.getOrDefault(key, 0), totalTake);
        if (fromStock > 0) {
            decrement(stock, key, fromStock);
            addTo(baseUsed, key, fromStock);
            holds.add(new Held(key, fromStock, -1));
            taken += fromStock;
        }
        int remaining = totalTake - taken;
        if (remaining > 0) {
            int fromProduced = Math.min(produced.getOrDefault(key, 0), remaining);
            if (fromProduced > 0) {
                int left = fromProduced;
                for (Lot lot : lots) {
                    if (left == 0) {
                        break;
                    }
                    if (!lot.resource.equals(key) || lot.remaining <= 0) {
                        continue;
                    }
                    int take = Math.min(lot.remaining, left);
                    lot.remaining -= take;
                    left -= take;
                    holds.add(new Held(key, take, lot.producerStage));
                }
                decrement(produced, key, fromProduced);
                taken += fromProduced;
            }
        }
        return taken;
    }

    void recordProducedEdges(int consumerStage, List<Held> holds) {
        for (Held held : holds) {
            if (held.producerStage >= 0) {
                edges.add(EdgeBuilder.material(held.producerStage, consumerStage, held.resource,
                        held.amount));
            }
        }
    }

    void addEdge(PlanEdge edge) {
        edges.add(Objects.requireNonNull(edge, "edge"));
    }

    void appendStage(PlanStage stage, Map<ResourceKey, Integer> guaranteedOutputs) {
        Objects.requireNonNull(stage, "stage");
        if (stage.index() != stages.size()) {
            throw new IllegalArgumentException("stage index must equal current stage count");
        }
        stages.add(stage);
        for (Map.Entry<ResourceKey, Integer> entry : stage.consumed().entrySet()) {
            addTo(consumedTotal, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<ResourceKey, Integer> entry : guaranteedOutputs.entrySet()) {
            if (entry.getValue() <= 0) {
                continue;
            }
            addTo(produced, entry.getKey(), entry.getValue());
            lots.add(new Lot(stage.index(), entry.getKey(), entry.getValue()));
        }
    }

    Map<ResourceKey, Integer> committedWith(List<Held> holds) {
        LinkedHashMap<ResourceKey, Integer> result = new LinkedHashMap<>(consumedTotal);
        for (Held held : holds) {
            addTo(result, held.resource, held.amount);
        }
        return sortedMap(result);
    }

    Map<ResourceKey, Integer> consumedFrom(List<Held> holds) {
        LinkedHashMap<ResourceKey, Integer> result = new LinkedHashMap<>();
        for (Held held : holds) {
            addTo(result, held.resource, held.amount);
        }
        return sortedMap(result);
    }

    Map<ResourceKey, Integer> availableForOrdering() {
        LinkedHashMap<ResourceKey, Integer> result = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : stock.entrySet()) {
            addTo(result, entry.getKey(), entry.getValue());
        }
        for (Map.Entry<ResourceKey, Integer> entry : produced.entrySet()) {
            addTo(result, entry.getKey(), entry.getValue());
        }
        LinkedHashMap<ResourceKey, Integer> positive = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : sortedMap(result).entrySet()) {
            if (entry.getValue() > 0) {
                positive.put(entry.getKey(), entry.getValue());
            }
        }
        return positive;
    }

    int availableRaw(ResourceKey key) {
        long total = (long) stock.getOrDefault(key, 0) + produced.getOrDefault(key, 0);
        return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total;
    }

    int stockAmount(ResourceKey key) {
        return stock.getOrDefault(key, 0);
    }

    int producedAmount(ResourceKey key) {
        return produced.getOrDefault(key, 0);
    }

    Map<ResourceKey, Integer> baseResourcesUsed() {
        LinkedHashMap<ResourceKey, Integer> positive = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : sortedMap(baseUsed).entrySet()) {
            if (entry.getValue() > 0) {
                positive.put(entry.getKey(), entry.getValue());
            }
        }
        return Collections.unmodifiableMap(positive);
    }

    List<PlanStage> stages() {
        return Collections.unmodifiableList(new ArrayList<>(stages));
    }

    List<PlanEdge> edges() {
        return Collections.unmodifiableList(new ArrayList<>(edges));
    }

    int stageCount() {
        return stages.size();
    }

    private static LinkedHashMap<ResourceKey, Integer> sortedMap(Map<ResourceKey, Integer> source) {
        TreeMap<String, ResourceKey> order = new TreeMap<>();
        for (ResourceKey key : source.keySet()) {
            order.put(key.canonical(), key);
        }
        LinkedHashMap<ResourceKey, Integer> sorted = new LinkedHashMap<>();
        for (ResourceKey key : order.values()) {
            Integer amount = source.get(key);
            if (amount != null && amount > 0) {
                sorted.put(key, amount);
            }
        }
        return sorted;
    }

    private static void decrement(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        int left = map.getOrDefault(key, 0) - amount;
        if (left < 0) {
            throw new IllegalStateException("negative ledger amount");
        }
        if (left == 0) {
            map.remove(key);
        } else {
            map.put(key, left);
        }
    }

    private static void addTo(Map<ResourceKey, Integer> map, ResourceKey key, int amount) {
        long total = (long) map.getOrDefault(key, 0) + amount;
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("ledger amount overflow");
        }
        if (total > 0) {
            map.put(key, (int) total);
        }
    }
}
