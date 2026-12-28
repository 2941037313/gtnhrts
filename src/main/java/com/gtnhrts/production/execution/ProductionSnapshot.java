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
import java.util.List;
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

    static Map<String, Integer> amounts(Map<ItemKey, Integer> items) {
        var out = new LinkedHashMap<String, Integer>();
        items.forEach((k, v) -> out.put(k.canonicalKey(), v));
        return Collections.unmodifiableMap(out);
    }

    static Object station(WorldStation s) {
        if (s == null) return null;
        return fields("pos", pos(s.pos), "controller", pos(s.getTelemetryPos()), "type", s.type.name(),
                "machine", s.machineId, "tier", s.tier, "circuit", s.configuredCircuit, "heat", s.heatCapacity);
    }

    static Object plan(ProductionPlan plan) {
        var stages = new ArrayList<Object>();
        for (var stage : plan.stages) {
            var recipe = stage.recipe;
            var extra = new ArrayList<Object>();
            for (var item : stage.actualExtraOutputs()) {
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
                "initialStock", amounts(plan.initialStockSnapshot), "baseUsed", amounts(plan.baseResourcesUsed),
                "cellBootstrap", plan.fluidCellBootstrapStageIndex);
    }

    static Object storage(StationRegistry registry) {
        var result = new ArrayList<Object>();
        registry.getStorageContentsSnapshot().forEach((p, items) ->
                result.add(fields("pos", pos(p), "items", amounts(items),
                        "olderThan60s", registry.isStorageCacheOlderThan(p, 60_000))));
        return List.copyOf(result);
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

    static Object machine(ActiveMachineRun run) {
        return fields("stage", run.stage.stageIndex, "station", station(run.assignedStation),
                "loaded", run.loadedOnce, "startedTick", run.loadedAtTick, "received", run.collectedOutput,
                "remainingItems", amounts(run.remainingItemsToLoad), "remainingFluids", amounts(run.remainingFluidsToLoad),
                "controllers", run.controllerCount(), "observedActive", run.observedActiveControllers());
    }
}
