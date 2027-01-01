package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;

/** Client-thread copies only. Never enqueue a World, ItemStack, slot or live inventory map. */
final class ProductionSnapshot {
    private ProductionSnapshot() {}

    static Map<String, Object> fields(Object... pairs) {
        var copy = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) copy.put((String) pairs[i], pairs[i + 1]);
        }
        return Collections.unmodifiableMap(copy);
    }

    static List<Integer> pos(BlockPos3 p) {
        return p == null ? null : List.of(p.x, p.y, p.z);
    }

    /** Count canonical key lengths as we copy. History can charge even a large stock map in O(1). */
    static final class Amounts extends java.util.AbstractMap<String, Integer> {
        private final Map<String, Integer> values;
        final long weight;

        Amounts(Map<ItemKey, Integer> items, OrderStock filter) {
            var out = new LinkedHashMap<String, Integer>();
            long bytes = 48;
            for (var entry : items.entrySet()) {
                if (filter != null && !filter.relevant(entry.getKey())) continue;
                var key = entry.getKey().canonicalKey();
                out.put(key, entry.getValue());
                bytes += 48 + 40 + 2L * key.length() + 48;
            }
            values = Collections.unmodifiableMap(out);
            weight = bytes;
        }

        @Override public Set<Entry<String, Integer>> entrySet() { return values.entrySet(); }
        @Override public Integer get(Object key) { return values.get(key); }
    }

    static Map<String, Integer> amounts(Map<ItemKey, Integer> items) {
        return new Amounts(items, null);
    }

    static Object station(WorldStation s) {
        if (s == null) return null;
        return fields("pos", pos(s.pos), "controller", pos(s.getTelemetryPos()), "type", s.type.name(),
                "machine", s.machineId, "tier", s.tier, "circuit", s.configuredCircuit, "heat", s.heatCapacity);
    }

    /** Index exact keys and wildcard families once, so an ME listing takes one linear pass. */
    static final class OrderStock {
        private final Set<ItemKey> exact = new HashSet<>();
        private final Set<String> wildcard = new HashSet<>(), families = new HashSet<>(), fluids = new HashSet<>();

        void include(ItemKey key) {
            if (!exact.add(key)) return;
            families.add(key.registryId);
            if (key.meta == ItemKey.WILDCARD_META) wildcard.add(key.registryId);
            String fluid = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
            if (fluid != null) fluids.add(fluid);
        }

        boolean relevant(ItemKey key) {
            if (exact.contains(key) || wildcard.contains(key.registryId)
                    || key.meta == ItemKey.WILDCARD_META && families.contains(key.registryId)) return true;
            int tic = key.registryId.indexOf("#tic=");
            if (tic > 0 && families.contains(key.registryId.substring(0, tic))) return true;
            if (fluids.isEmpty()) return false;
            String fluid = ItemKeyAdapter.MatchLogic.extractFluidNameFromKey(key);
            if (fluid != null) return fluids.contains(fluid);
            return ItemKeyAdapter.isVariableCapacityFluidCarrierKey(key) || key.hasOreTag("cellEmpty")
                    || key.hasOreTag("bucketEmpty") || "minecraft:bucket".equals(key.registryId)
                    || "IC2:itemCellEmpty".equals(key.registryId);
        }

        Map<String, Integer> select(Map<ItemKey, Integer> stock) {
            return new Amounts(stock, this);
        }
    }

    static Object plan(ProductionPlan plan, OrderStock filter) {
        filter.include(plan.target);
        plan.baseResourcesUsed.keySet().forEach(filter::include);
        var stages = new ArrayList<Object>();
        for (var stage : plan.stages) {
            var recipe = stage.recipe;
            filter.include(recipe.primaryOutput);
            stage.consumedInputs.keySet().forEach(filter::include);
            stage.requiredTools.forEach(filter::include);
            var extra = new ArrayList<Object>();
            for (var item : stage.actualExtraOutputs()) {
                filter.include(item.item);
                extra.add(fields("key", item.item.canonicalKey(), "quantity", item.count));
            }
            stages.add(fields("stage", stage.stageIndex, "recipe", recipe.recipeId, "kind", recipe.kind.name(),
                    "station", station(stage.station), "batches", stage.batches, "inputs", amounts(stage.consumedInputs),
                    "tools", stage.requiredTools.stream().map(ItemKey::canonicalKey).toList(),
                    "dependsOn", List.copyOf(stage.dependsOn), "output", recipe.primaryOutput.canonicalKey(),
                    "quantity", stage.expectedOutputCount, "extraOutputs", List.copyOf(extra),
                    "chance", recipe.outputChance, "recipeTicks", recipe.durationTicks,
                    "layer", plan.dependencyLayer(stage.stageIndex), "criticalTicks", plan.getCriticalPathTicks(stage.stageIndex)));
        }
        return fields("target", plan.target.canonicalKey(), "quantity", plan.targetCount, "stages", List.copyOf(stages),
                "initialStock", filter.select(plan.initialStockSnapshot), "baseUsed", amounts(plan.baseResourcesUsed),
                "cellBootstrap", plan.fluidCellBootstrapStageIndex);
    }

    static final class Storage {
        private final OrderStock filter;
        private final List<Object> matching = new ArrayList<>();
        private int locations;
        private long entries;

        Storage(OrderStock filter) { this.filter = filter; }

        void add(BlockPos3 at, Map<ItemKey, Integer> stock, boolean old) {
            locations++;
            entries += stock.size();
            var selected = filter.select(stock);
            if (!selected.isEmpty())
                matching.add(fields("pos", pos(at), "items", selected, "olderThan60s", old));
        }

        List<Object> contents() { return List.copyOf(matching); }
        Object totals() { return fields("locations", locations, "entries", entries); }
    }

    static Storage storage(StationRegistry registry, OrderStock filter) {
        var result = new Storage(filter);
        registry.visitReadableStock((p, items) -> result.add(p, items, registry.isStorageCacheOlderThan(p, 60_000)));
        return result;
    }

    record Stack(String key, int count, int damage, int maxDamage, int craftUses) {}
    private static Stack stack(ItemStack item) {
        if (item == null || item.stackSize <= 0) return null;
        ItemKey key = ItemKeyAdapter.fromStack(item);
        return new Stack(key == null ? "unknown" : key.canonicalKey(), item.stackSize,
                item.getItemDamage(), item.getMaxDamage(), key == null ? -1 : key.remainingCraftUses);
    }

    static Object position(Minecraft mc) {
        if (mc == null || mc.thePlayer == null) return null;
        var player = mc.thePlayer;
        return fields("dimension", player.dimension, "xyz", List.of(player.posX, player.posY, player.posZ));
    }

    // Empty slots are omitted from the full image. Cursor uses slot -1.
    static Map<Integer, Stack> slots(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return null;
        var inventory = mc.thePlayer.inventory;
        var slots = new LinkedHashMap<Integer, Stack>();
        for (int i = -1; i < inventory.mainInventory.length; i++) {
            var value = stack(i < 0 ? inventory.getItemStack() : inventory.mainInventory[i]);
            if (value != null) slots.put(i, value);
        }
        return Collections.unmodifiableMap(slots);
    }

    private static Map<String, Integer> observed(List<com.gtnhrts.world.MachineReading.Content> values) {
        if (values.isEmpty()) return null;
        var items = new LinkedHashMap<ItemKey, Integer>();
        for (var value : values) items.merge(value.key(), value.amount(), StageSupplies::add);
        return amounts(items);
    }

    static Object observation(ActiveMachineRun run) {
        var sample = run.reading();
        var station = run.assignedStation;
        var observations = com.gtnhrts.world.WorkshopObservations.get();
        if (sample == null && station != null) sample = observations.sample(station);
        var data = sample == null ? null : sample.current();
        var work = data == null ? null : data.work();
        var ports = new ArrayList<Object>();
        for (boolean output : List.of(false, true)) {
            for (var bay : run.bays(output, run.hudSince())) {
                var stock = bay.stock();
                ports.add(fields("pos", pos(bay.pos()), "input", !output,
                        "waila", observations.response(bay.pos()),
                        "source", stock == null ? null : stock.source(),
                        "observedMs", stock == null ? null : stock.observedMs(),
                        "complete", stock == null ? null : stock.complete(),
                        "slots", bay.size().slots(), "tankMb", bay.size().tankMb(),
                        "largestStack", bay.size().largestStack(),
                        "visible", stock == null ? null : observed(stock.entries())));
            }
        }
        var space = run.outputSpace(System.currentTimeMillis());
        var controllers = new ArrayList<Object>();
        if (station != null) for (var member : run.parallel == null ? List.of(station) : run.parallel.members) {
            var p = member.getTelemetryPos();
            var reading = observations.sample(member);
            controllers.add(fields("pos", pos(p), "waila", observations.response(p),
                    "progress", reading == null ? null : reading.current().work().progress(),
                    "total", reading == null ? null : reading.current().work().total()));
        }
        return fields("source", data == null ? "UNKNOWN" : data.source().name(),
                "controllers", controllers,
                "observedMs", data == null ? null : data.observedMs(), "conflict", sample == null ? null : sample.conflict(),
                "progress", work == null ? null : work.progress(), "total", work == null ? null : work.total(),
                "active", work == null ? null : work.active(), "allowed", work == null ? null : work.allowed(),
                "stuttering", work == null ? null : work.stuttering(), "outputBlocked", work == null ? null : work.outputBlocked(),
                "ventBlocked", work == null ? null : work.ventBlocked(), "incomplete", data == null || data.structure() == null ? null : data.structure().incomplete(),
                "cycleExpected", data == null ? null : observed(data.expected()),
                "inputSlots", data == null ? null : observed(data.inputs()),
                "outputSlots", data == null ? null : observed(data.outputs()),
                "ports", ports.isEmpty() ? null : List.copyOf(ports),
                "outputBatches", space.measured() ? space.batches() : null,
                "freeBatches", space.freeBatches() == Integer.MAX_VALUE ? null : space.freeBatches(),
                "pickupTick", run.pickup.due() < 0 ? null : run.pickup.due(), "pickupReason", run.pickup.reason(),
                "received", run.collectedOutput, "playerSupply", run.playerSupply(), "due", run.expectedHarvest());
    }

    static Object machine(ActiveMachineRun run) {
        return fields("stage", run.stage.stageIndex, "station", station(run.assignedStation),
                "loaded", run.loadedOnce, "startedTick", run.loadedAtTick, "received", run.collectedOutput,
                "playerSupply", run.playerSupply(),
                "remainingItems", amounts(run.remainingItemsToLoad), "remainingFluids", amounts(run.remainingFluidsToLoad),
                "controllers", run.controllerCount(), "observedActive", run.observedActiveControllers());
    }
}
