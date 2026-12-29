package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.production.recipe.ProductionPlanner.FluidContainerStockMirrorPolicy;
import com.gtnhrts.world.WorldStation;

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
    private final boolean strictTanks;
    private final Map<BlockPos3, Map<ItemKey, Integer>> tanks = new LinkedHashMap<>();
    private final Map<BlockPos3, Map<ItemKey, Integer>> producedMelt = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> remainingUses = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> tools = new LinkedHashMap<>();
    private final Map<ItemKey, Integer> planned = new LinkedHashMap<>();
    private final Set<ItemKey> stockInputs = new LinkedHashSet<>();
    private double stockCost;

    Set<ItemKey> stockInputs() {
        return stockInputs;
    }

    double stockCost() {
        return stockCost;
    }

    ShortageInventory(Map<ItemKey, Integer> stock, Map<ItemKey, Integer> mirrored,
                      Map<BlockPos3, Map<ItemKey, Integer>> tanks) {
        this.available = new LinkedHashMap<>(stock);
        this.mirrored = new LinkedHashMap<>(mirrored);
        strictTanks = tanks != null;
        if (strictTanks) tanks.forEach((pos, contents) -> this.tanks.put(pos, new LinkedHashMap<>(contents)));
    }

    /** 每件工具跨工序复用，同一工序的每个槽位各占一件。合成台和树场还要扣除每个工序实际占用的耐久。 */
    RecipeTreeNode takeTool(IngredientSpec spec, int uses) {
        return takeTool(spec, uses, false);
    }

    RecipeTreeNode takeTool(IngredientSpec spec, int uses, boolean partial) {
        return takeTool(spec, uses, partial, List.of());
    }

    RecipeTreeNode takeTool(IngredientSpec spec, int uses, boolean partial, List<ItemKey> occupied) {
        for (ItemKey tool : tools.keySet()) {
            if (java.util.Collections.frequency(occupied, tool) >= tools.get(tool)) continue;
            int left = remainingUses.getOrDefault(tool, -1);
            if (partial && spec.accepts(tool) && left > 0 && left < uses) {
                remainingUses.put(tool, 0);
                return RecipeTreeNode.wornTool(tool, left);
            }
            if (spec.accepts(tool) && spendUses(tool, uses)) return RecipeTreeNode.allocated(tool, 1, 1, true);
        }
        for (ItemKey pattern : spec.alternatives) {
            for (var entry : available.entrySet()) {
                ItemKey key = entry.getKey();
                if (entry.getValue() <= 0 || !key.matches(pattern)) continue;
                boolean produced = planned.getOrDefault(key, 0) > 0;
                if (partial && !produced && !tools.containsKey(key) && key.remainingCraftUses > 0 && key.remainingCraftUses < uses) {
                    withdraw(key, 1, null, true, null);
                    tools.merge(key, 1, Integer::sum);
                    remainingUses.put(key, 0);
                    return RecipeTreeNode.wornTool(key, key.remainingCraftUses);
                }
                // 同一键下多件工具的耐久已在扫描时合计，不能按剩余件数重复领取。
                if (!produced && !spendUses(key, uses)) continue;
                int earlier = withdraw(key, 1, null, true, null);
                if (produced) reserveProducedTool(key);
                else tools.merge(key, 1, Integer::sum);
                return RecipeTreeNode.allocated(key, 1, earlier, true);
            }
        }
        if (partial) for (ItemKey tool : tools.keySet()) {
            if (java.util.Collections.frequency(occupied, tool) >= tools.get(tool)) continue;
            if (tool.remainingCraftUses > 0 && spec.accepts(tool)) return RecipeTreeNode.wornTool(tool, 0);
        }
        return null;
    }

    private boolean spendUses(ItemKey tool, int uses) {
        int left = remainingUses.getOrDefault(tool, tool.remainingCraftUses);
        if (left < 0 || uses <= 0) return true;
        if (left < uses) return false;
        remainingUses.put(tool, left - uses);
        return true;
    }

    void reserveProducedTool(ItemKey tool) {
        tools.merge(tool, 1, Integer::sum);
        // 补做的工具沿用正式规划器的规则，实际耐久留给合成时核对。
        remainingUses.put(tool, -1);
    }

    private int usable(ItemKey key, Set<ItemKey> ancestors, BlockPos3 smeltery) {
        int amount = available.getOrDefault(key, 0);
        if (amount <= 0 || RecipeSelection.matchesAnyVisiting(key, ancestors)) return 0;
        if (key.isSmelteryFluid() && smeltery != null) {
            if (strictTanks) {
                amount = Math.min(amount, tanks.getOrDefault(smeltery, Map.of()).getOrDefault(key, 0));
            } else {
                // 初始熔液只有汇总值时仍可共享，试算期间新熔出的金属只能留在产出炉。
                for (var tank : tanks.entrySet()) {
                    if (!smeltery.equals(tank.getKey())) amount -= tank.getValue().getOrDefault(key, 0);
                }
            }
        }
        if (key.isFluid() && !mirrored.isEmpty()) {
            amount -= FluidContainerStockMirrorPolicy.computeAncestorLockedFluidMb(
                    key.getFluidName(), mirrored, ancestors);
        }
        if (!tools.containsKey(key) && RecipeSelection.isProtectedReusableMoldShapeOrTool(key)) amount--;
        return Math.max(0, amount);
    }

    private static int debit(Map<ItemKey, Integer> pool, ItemKey key, int count) {
        if (pool == null) return 0;
        int previous = pool.getOrDefault(key, 0);
        int amount = Math.min(count, previous);
        if (amount > 0) pool.put(key, previous - amount);
        return amount;
    }

    private int withdrawMelt(ItemKey key, int count, BlockPos3 smeltery) {
        int carried = 0;
        // 按正式规划的炉缸顺序取料，只有从同一座炉取到的本单余量才免计材料成本。
        for (var tank : tanks.entrySet()) {
            if (smeltery != null && !smeltery.equals(tank.getKey())) continue;
            int taken = debit(tank.getValue(), key, count);
            carried += debit(producedMelt.get(tank.getKey()), key, taken);
            count -= taken;
            if (count == 0) break;
        }
        return carried;
    }

    private int withdraw(ItemKey key, int count, BlockPos3 smeltery, boolean tool, Set<ItemKey> ancestors) {
        int carried = key.isSmelteryFluid() ? withdrawMelt(key, count, smeltery) : debit(planned, key, count);
        if (!tool && count > carried) {
            stockCost += RecipeStep.materialUnits(key, count - carried);
            stockInputs.add(key);
        }
        int previous = available.getOrDefault(key, 0);
        available.put(key, previous - count);
        FluidContainerStockMirrorPolicy.applyMirroredConsumption(available, mirrored, key, previous, count, ancestors);
        return carried;
    }

    static final class Portion {
        int taken;
        int fromEarlier;
        ItemKey lastKey;
        private record Share(int amount, int earlier) {}
        // Only mixed slots need a breakdown. Keep the usual single-item case allocation-free.
        private Map<ItemKey, Share> mixed;

        private void add(ItemKey key, int amount, int earlier) {
            if (lastKey != null && mixed == null && !lastKey.equals(key)) {
                mixed = new LinkedHashMap<>();
                mixed.put(lastKey, new Share(taken, fromEarlier));
            }
            if (mixed != null) {
                mixed.merge(key, new Share(amount, earlier),
                        (a, b) -> new Share(a.amount + b.amount, a.earlier + b.earlier));
            }
            taken += amount;
            fromEarlier += earlier;
            lastKey = key;
        }

        void include(Portion extra) {
            if (extra.taken == 0) return;
            if (extra.mixed == null) add(extra.lastKey, extra.taken, extra.fromEarlier);
            else extra.mixed.forEach((key, share) -> add(key, share.amount, share.earlier));
        }

        /** Split materials only for display. The caller has already chosen the route and debited the stock. */
        RecipeTreeNode display(int required, RecipeTreeNode remainder, List<RecipeTreeNode> inputs) {
            if (taken == 0) return remainder;
            ItemKey item = remainder == null ? lastKey : remainder.item;
            int same = taken, earlier = fromEarlier;
            if (mixed != null) {
                for (var entry : mixed.entrySet()) {
                    if (item.equals(entry.getKey())) continue;
                    var share = entry.getValue();
                    inputs.add(RecipeTreeNode.allocated(entry.getKey(), share.amount, share.earlier, false));
                    same -= share.amount;
                    earlier -= share.earlier;
                }
            } else if (!item.equals(lastKey)) {
                inputs.add(RecipeTreeNode.allocated(lastKey, taken, fromEarlier, false));
                return remainder;
            }
            if (remainder == null) return RecipeTreeNode.allocated(item, same, earlier, false);
            return same == 0 ? remainder : remainder.withAllocatedInputs(required - taken + same, same, earlier);
        }
    }

    Portion take(List<ItemKey> alternatives, int needed, int quantum, Set<ItemKey> ancestors,
                 BlockPos3 smeltery, Map<ItemKey, Integer> used) {
        Portion result = new Portion();
        if (needed <= 0) return result;
        for (ItemKey pattern : alternatives) {
            if (pattern == null) continue;
            for (ItemKey key : available.keySet()) {
                if (!key.matches(pattern)) continue;
                int amount = Math.min(needed - result.taken, usable(key, ancestors, smeltery));
                if (amount < needed - result.taken && quantum > 1) amount -= amount % quantum;
                if (amount == 0) continue;
                result.add(key, amount, withdraw(key, amount, smeltery, false, ancestors));
                used.merge(key, amount, ShortageInventory::add);
                if (result.taken >= needed) return result;
            }
        }
        return result;
    }

    /** 只能补扣本轮生成且尚未分配的余量。炉缸分配和流体容器需要各自的专用路径。 */
    int takeSurplus(ItemKey key, int missing, Set<ItemKey> ancestors) {
        if (key.isFluid() || key.isSmelteryFluid() || missing <= 0) return 0;
        int count = Math.min(missing, planned.getOrDefault(key, 0));
        if (count <= 0) return 0;
        count = Math.min(count, usable(key, ancestors, null));
        return count <= 0 ? 0 : withdraw(key, count, null, false, ancestors);
    }

    void credit(ItemKey key, int amount, WorldStation station) {
        if (key == null || amount <= 0) return;
        available.merge(key, amount, ShortageInventory::add);
        if (!key.isSmelteryFluid()) {
            planned.merge(key, amount, ShortageInventory::add);
        } else if (station != null) {
            tanks.computeIfAbsent(station.pos, ignored -> new LinkedHashMap<>())
                    .merge(key, amount, ShortageInventory::add);
            producedMelt.computeIfAbsent(station.pos, ignored -> new LinkedHashMap<>())
                    .merge(key, amount, ShortageInventory::add);
        }
    }

    private static int add(int first, int second) {
        return (int) Math.min(Integer.MAX_VALUE, (long) first + second);
    }
}
