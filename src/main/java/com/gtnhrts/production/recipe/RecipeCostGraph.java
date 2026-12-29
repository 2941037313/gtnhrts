package com.gtnhrts.production.recipe;

import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.concurrent.CancellationException;

/** Published prices never contain a player's stock. Only the builder retains the reverse hyperedges. */
public final class RecipeCostGraph {
    private record Price(double unit, RecipeStep recipe) {}
    private static final double UNKNOWN = Double.POSITIVE_INFINITY;
    private final Map<ItemKey, Price> prices;

    private RecipeCostGraph(Map<ItemKey, Price> prices) {
        this.prices = Map.copyOf(prices);
    }

    public double minCost(ItemKey key) {
        Price price = prices.get(key);
        return price == null ? UNKNOWN : price.unit;
    }

    public RecipeStep bestRecipe(ItemKey key) {
        Price price = prices.get(key);
        return price == null ? null : price.recipe;
    }

    private static double work(RecipeStep step) {
        return 1 + step.durationTicks / 20.0;
    }

    private static double yieldOf(RecipeStep step) {
        return step.primaryOutputCount * (step.outputChance / 10000.0);
    }

    private static boolean consumed(IngredientSpec input) {
        return !input.nonConsumed && !input.isProgrammedCircuit && input.count > 0;
    }

    /** Price the missing part of each slot. Reserve stock once even for a repeated grid ingredient. */
    double quote(RecipeStep recipe, Map<ItemKey, Integer> stock, int batches) {
        if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) return 0;
        double total = work(recipe) * batches;
        Map<ItemKey, Long> used = new HashMap<>();
        for (var input : recipe.inputs) {
            if (!consumed(input)) continue;
            long need = (long) input.count * batches;
            double best = UNKNOWN;
            ItemKey selected = null;
            long take = 0;
            for (var key : input.stockAlternatives(stock.keySet())) {
                if (key == null) continue;
                long have = Math.min(need, Math.max(0L, stock.getOrDefault(key, 0) - used.getOrDefault(key, 0L)));
                // A storage form made from the requested material cannot supply it again.
                var upstream = bestRecipe(key);
                if (have < need && upstream != null && upstream.inputs.stream().anyMatch(slot ->
                        consumed(slot) && slot.alternatives.size() == 1
                                && recipe.primaryOutput.equals(slot.alternatives.get(0)))) continue;
                double value = have == need ? 0 : (need - have) * minCost(key);
                if (value < best) {
                    best = value;
                    selected = key;
                    take = have;
                    if (value == 0) break;
                }
            }
            if (selected == null) return UNKNOWN;
            if (take > 0) used.merge(selected, take, Long::sum);
            total += best;
        }
        return total / (batches * yieldOf(recipe));
    }

    static RecipeCostGraph build(Iterable<RecipeStep> recipes, List<WorldStation> stations) {
        var builder = new Builder(stations);
        for (var recipe : recipes) builder.add(recipe);
        return builder.finish();
    }

    private static final class Edge {
        final RecipeStep recipe;
        int missing;
        double sum;

        Edge(RecipeStep recipe) {
            this.recipe = recipe;
            sum = work(recipe);
        }
    }

    // Alternatives share a slot. A lower price can arrive after a bulk-output edge fires,
    // so settled vertices may be reopened and only the changed slot's contribution is replaced.
    private static final class Slot {
        final Edge edge;
        final int amount;
        double best = UNKNOWN;

        Slot(Edge edge, int amount) {
            this.edge = edge;
            this.amount = amount;
        }
    }

    private record Update(ItemKey item, double unit) {}

    static final class Builder {
        private final List<WorldStation> stations;
        private final Map<String, List<WorldStation>> machines = new HashMap<>();
        private final Map<ItemKey, List<Slot>> users = new HashMap<>();
        private final Map<ItemKey, Price> prices = new HashMap<>();
        private final PriorityQueue<Update> queue = new PriorityQueue<>(Comparator.comparingDouble(Update::unit));

        Builder(List<WorldStation> stations) {
            this.stations = stations;
        }

        void add(RecipeStep raw) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            var recipe = RecipeDirection.productionRecipe(raw);
            if (recipe == null || !RecipeDirection.automatic(recipe)) return;
            if (ProductionPlanner.canRunByHand(recipe.kind)) {
                link(recipe);
                return;
            }
            var candidates = machines.computeIfAbsent(recipe.machineId, id -> stations.stream()
                    .filter(station -> station != null && station.supportsMachine(id, 0)).toList());
            if (candidates.isEmpty()) return;
            var slots = StageMetrics.machineSlots(recipe);
            boolean plain = false;
            HashSet<ProductionLine.Setup> setups = null;
            for (var station : candidates) {
                var local = slots.matchStation(station, recipe);
                if (local == null) continue;
                if (local == recipe) {
                    if (!plain) link(recipe);
                    plain = true;
                } else {
                    if (setups == null) setups = new HashSet<>();
                    if (setups.add(station.setup)) link(local);
                }
            }
        }

        private void link(RecipeStep recipe) {
            seed(recipe.primaryOutput);
            if (recipe.kind == RecipeStep.Kind.PASSIVE_LINE) {
                relax(recipe.primaryOutput, 0.000001, recipe);
                return;
            }
            var edge = new Edge(recipe);
            for (var input : recipe.inputs) {
                if (!consumed(input)) continue;
                var slot = new Slot(edge, input.count);
                edge.missing++;
                for (var item : input.alternatives) {
                    if (item == null || item.equals(recipe.primaryOutput)) continue;
                    users.computeIfAbsent(item, key -> {
                        seed(key);
                        return new ArrayList<>();
                    }).add(slot);
                }
            }
            if (edge.missing == 0) relax(recipe.primaryOutput, edge.sum / yieldOf(recipe), recipe);
        }

        private void seed(ItemKey item) {
            if (!prices.containsKey(item) && RawMaterials.canGather(item))
                relax(item, item.isFluid() ? 0.001 : 1, null);
        }

        private void relax(ItemKey item, double unit, RecipeStep recipe) {
            var old = prices.get(item);
            if (old != null && old.unit <= unit || !(unit > 0) || !Double.isFinite(unit)) return;
            prices.put(item, new Price(unit, recipe));
            queue.add(new Update(item, unit));
        }

        RecipeCostGraph finish() {
            while (!queue.isEmpty()) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                var next = queue.remove();
                if (prices.get(next.item).unit != next.unit) continue;
                var dependencies = users.get(next.item);
                if (dependencies == null) continue;
                for (var slot : dependencies) {
                    if (next.unit >= slot.best) continue;
                    var edge = slot.edge;
                    if (slot.best == UNKNOWN) edge.missing--;
                    else edge.sum -= slot.best * slot.amount;
                    slot.best = next.unit;
                    edge.sum += slot.best * slot.amount;
                    if (edge.missing == 0)
                        relax(edge.recipe.primaryOutput, edge.sum / yieldOf(edge.recipe), edge.recipe);
                }
            }
            return new RecipeCostGraph(prices);
        }
    }
}
