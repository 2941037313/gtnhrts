package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner.FluidContainerStockMirrorPolicy;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一次缺料试算的独立库存。假设每个缺口都能补齐，按加工顺序把整批余量留给后面的工序。
 * 此处的产物只用于比较方案，不写回执行计划或仓储快照。
 */
final class ShortageInventory {
    final Map<ItemKey, Integer> available;
    final Map<ItemKey, Integer> mirrored;
    private final Map<BlockPos3, Map<ItemKey, Integer>> tanks;
    private final Set<ItemKey> tools = new LinkedHashSet<>();
    private final Map<ItemKey, Integer> planned = new LinkedHashMap<>();
    private double stockCost;

    double stockCost() {
        return stockCost;
    }

    ShortageInventory(Map<ItemKey, Integer> stock, Map<ItemKey, Integer> mirrored,
                      Map<BlockPos3, Map<ItemKey, Integer>> tanks) {
        this.available = new LinkedHashMap<>(stock);
        this.mirrored = new LinkedHashMap<>(mirrored);
        this.tanks = tanks;
    }

    ItemKey heldTool(IngredientSpec spec) {
        for (ItemKey tool : tools) {
            if (spec.accepts(tool)) return tool;
        }
        return null;
    }

    int reserveTool(ItemKey tool, boolean fromStock) {
        return tools.add(tool) && fromStock ? withdraw(tool, 1, null, true) : 0;
    }

    private int usable(ItemKey key, Set<ItemKey> ancestors, BlockPos3 smeltery) {
        int amount = available.getOrDefault(key, 0);
        if (amount <= 0 || RecipeSelection.matchesAnyVisiting(key, ancestors)) return 0;
        if (key.isSmelteryFluid() && smeltery != null && tanks != null) {
            Map<ItemKey, Integer> tank = tanks.getOrDefault(smeltery, Collections.emptyMap());
            amount = Math.min(amount, tank.getOrDefault(key, 0));
        }
        if (key.isFluid() && !mirrored.isEmpty()) {
            amount -= FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                    key.getFluidName(), mirrored, ancestors);
        }
        if (!tools.contains(key) && RecipeSelection.isProtectedReusableMoldShapeOrTool(key)) amount--;
        return Math.max(0, amount);
    }

    private int withdraw(ItemKey key, int count, BlockPos3 smeltery, boolean tool) {
        // 中间件已按原料计价，整批余量供后续工序使用时不再收取一次材料成本。
        int carried = Math.min(count, planned.getOrDefault(key, 0));
        if (carried > 0) planned.put(key, planned.get(key) - carried);
        if (!tool) stockCost += RecipeStep.materialUnits(key, count - carried);
        int previous = available.getOrDefault(key, 0);
        available.put(key, previous - count);
        FluidContainerStockMirrorPolicy.applyMirroredConsumption(available, mirrored, key, previous, count);
        if (key.isSmelteryFluid() && tanks != null && smeltery != null) {
            Map<ItemKey, Integer> tank = tanks.get(smeltery);
            if (tank != null) tank.put(key, Math.max(0, tank.getOrDefault(key, 0) - count));
        }
        return carried;
    }

    static final class Portion {
        int taken;
        int fromEarlier;
        ItemKey lastKey;
    }

    Portion take(List<ItemKey> alternatives, int needed, int quantum, Set<ItemKey> ancestors,
                 BlockPos3 smeltery, Map<ItemKey, Integer> used) {
        Portion result = new Portion();
        for (ItemKey pattern : alternatives) {
            if (pattern == null) continue;
            for (ItemKey key : available.keySet()) {
                if (!key.matches(pattern)) continue;
                int amount = Math.min(needed - result.taken, usable(key, ancestors, smeltery));
                if (amount < needed - result.taken && quantum > 1) amount -= amount % quantum;
                if (amount == 0) continue;
                result.fromEarlier += withdraw(key, amount, smeltery, false);
                used.merge(key, amount, ShortageInventory::add);
                result.lastKey = key;
                result.taken += amount;
                if (result.taken >= needed) return result;
            }
        }
        return result;
    }

    void credit(ItemKey key, int amount, WorldStation station) {
        if (key == null || amount <= 0) return;
        planned.merge(key, amount, ShortageInventory::add);
        available.merge(key, amount, ShortageInventory::add);
        if (key.isSmelteryFluid() && tanks != null && station != null) {
            tanks.computeIfAbsent(station.pos, ignored -> new LinkedHashMap<>())
                    .merge(key, amount, ShortageInventory::add);
        }
    }

    private static int add(int first, int second) {
        return (int) Math.min(Integer.MAX_VALUE, (long) first + second);
    }
}
