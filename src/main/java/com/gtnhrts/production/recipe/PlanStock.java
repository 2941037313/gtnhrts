package com.gtnhrts.production.recipe;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 判断库存变动是否影响已经算出的路线。只比较工序用得到的数量，绝不把这个结果当作库存扣减表。
 * 例如做两块板要四锭，仓库从 40 变成 41 不影响这笔订单，降到三锭则必须重算。
 */
public final class PlanStock {
    private final Map<ItemKey, Integer> limits = new HashMap<>();
    // 同一物品可能对应多个订单。limits 存最后一个门槛，其他门槛只在实际出现时保存。
    private final Map<ItemKey, Set<Integer>> earlierLimits = new HashMap<>();
    private final Set<String> wildcardIds = new HashSet<>();
    private final Set<String> registryIds = new HashSet<>();
    private final Set<String> fluids = new HashSet<>();
    private final Set<String> circuitOres = new HashSet<>();
    private boolean watchesTools;
    private boolean unknownDemand;
    private boolean hasShortage;

    public PlanStock(List<ProductionPlan> plans, ItemKey emptyCell) {
        Map<ItemKey, Integer> reserved = new HashMap<>();
        Map<ItemKey, Integer> initial = plans.isEmpty() ? Map.of() : plans.get(0).initialStockSnapshot;
        for (ProductionPlan plan : plans) {
            Map<ItemKey, Integer> demand = new HashMap<>();
            Map<ItemKey, Integer> alternatives = new HashMap<>();
            Set<ItemKey> tools = new HashSet<>();
            for (ProductionPlan.PlannedStage stage : plan.stages) {
                stage.consumedInputs.forEach((key, n) -> demand.merge(key, n, PlanStock::add));
                tools.addAll(stage.requiredTools);
                watchAlternatives(stage.recipe, stage.batches, alternatives, tools);
                if (stage.recipe != null) {
                    watchFluid(stage.recipe.primaryOutput);
                    for (RecipeStep.ItemAmount extra : stage.recipe.extraOutputs) watchFluid(extra.item);
                }
            }
            // 已预留的初始库存和各工序的用料有重叠，取较大值。
            plan.baseResourcesUsed.forEach((key, n) -> demand.merge(key, n, Math::max));

            if (!plan.success) {
                hasShortage = true;
                watchTree(plan.rootTree, demand, alternatives, tools);
            }
            watchesTools |= !tools.isEmpty();
            for (ItemKey tool : tools) {
                demand.merge(tool, 1, PlanStock::add);
                alternatives.merge(tool, 1, PlanStock::add);
            }
            if (!plan.success) {
                for (ProductionPlan.MissingRequirement gap : plan.missing) {
                    if (gap.item != null && !gap.stationMissing) {
                        int before = plan.initialStockSnapshot.getOrDefault(gap.item, 0);
                        demand.merge(gap.item, add(before, gap.missingCount), Math::max);
                    }
                }
                // 未查完的分支仍可展示已查明的缺口，不能因为另一条产线一直产出就丢弃诊断。
                unknownDemand |= demand.isEmpty();
            }
            demand.keySet().forEach(this::watchFluid);
            alternatives.keySet().forEach(this::watchFluid);
            if (!fluids.isEmpty()) addContainerVolumes(demand);
            // 替代材料和实际用量通常重叠，不能把同一件材料算两遍。
            alternatives.forEach((key, n) -> demand.merge(key, n, Math::max));
            demand.forEach((key, n) -> {
                // 前序扣除满桶时也会扣减对应的流体，使用订单实际拿到的库存差额覆盖这种情况。
                int deducted = initial.getOrDefault(key, 0) - plan.initialStockSnapshot.getOrDefault(key, 0);
                int prior = Math.max(reserved.getOrDefault(key, 0), deducted);
                recordLimit(key, add(prior, n));
            });
            // 只有已规划成功的订单会预留材料。缺料路线不占库存，工具也可以跨单复用。
            if (plan.success) plan.baseResourcesUsed.forEach((key, n) -> reserved.merge(key, n, PlanStock::add));
        }
        if (!fluids.isEmpty()) {
            if (emptyCell != null) recordLimit(emptyCell, Integer.MAX_VALUE);
            recordLimit(ItemKey.of("IC2:itemCellEmpty", 0), Integer.MAX_VALUE);
        }
        for (ItemKey key : limits.keySet()) {
            registryIds.add(key.registryId);
            if (key.meta == ItemKey.WILDCARD_META) wildcardIds.add(key.registryId);
        }
    }

    private void recordLimit(ItemKey key, int need) {
        Integer prior = limits.putIfAbsent(key, need);
        if (prior == null || prior == need) return;
        earlierLimits.computeIfAbsent(key, k -> new HashSet<>()).add(Math.min(prior, need));
        if (need > prior) limits.put(key, need);
    }

    // 一单同时消耗 1 个水桶和 1000 mB 水，水桶本身也计入水库存，合计至少要有 2000 mB。
    private void addContainerVolumes(Map<ItemKey, Integer> demand) {
        demand.forEach((key, n) -> {
            ItemKeyAdapter.ContainedFluidInfo container = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(key);
            if (container == null || !fluids.contains(container.fluidName)) return;
            ItemKey fluid = ItemKey.fluid(container.fluidName);
            int mirrored = (int) Math.min(Integer.MAX_VALUE, (long) n * container.amountMb);
            demand.computeIfPresent(fluid, (k, need) -> add(need, mirrored));
        });
    }

    private static int add(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    private void watchFluid(ItemKey key) {
        if (key != null && key.isFluid()) {
            fluids.add(ItemKeyAdapter.MatchLogic.normalizeFluidName(key.getFluidName()));
        }
    }

    private void watchTree(RecipeTreeNode node, Map<ItemKey, Integer> demand,
                                  Map<ItemKey, Integer> alternatives, Set<ItemKey> tools) {
        if (node == null) return;
        if (node.item != null) {
            if (node.catalyst) tools.add(node.item);
            else demand.merge(node.item, Math.max(1, node.requiredCount), PlanStock::add);
        }
        watchAlternatives(node.recipe, node.batches, alternatives, tools);
        for (RecipeTreeNode child : node.children) watchTree(child, demand, alternatives, tools);
    }

    private void watchAlternatives(RecipeStep step, int batches, Map<ItemKey, Integer> alternatives,
                                          Set<ItemKey> tools) {
        if (step == null) return;
        for (IngredientSpec spec : step.inputs) {
            if (spec == null || spec.isProgrammedCircuit) continue;
            int qty = (int) Math.min(Integer.MAX_VALUE, (long) Math.max(1, batches) * spec.count);
            // 同一个矿辞可能重复注册。同一槽只记一份，相邻槽以及后续工序需要累加。
            var unique = spec.alternatives.size() < 2 ? spec.alternatives : new HashSet<>(spec.alternatives);
            for (ItemKey alt : unique) {
                if (alt == null) continue;
                String ore = CircuitIngredient.ore(alt);
                if (ore != null && spec.acceptsCircuitStock()) circuitOres.add(ore);
                if (spec.nonConsumed) tools.add(alt);
                else alternatives.merge(alt, Math.max(1, qty), PlanStock::add);
            }
        }
    }

    private int limit(ItemKey key) {
        if (!circuitOres.isEmpty() && !limits.containsKey(key)
                && !java.util.Collections.disjoint(circuitOres, key.oreTags)) return Integer.MAX_VALUE;
        if (wildcardIds.contains(key.registryId)
                || (key.meta == ItemKey.WILDCARD_META && registryIds.contains(key.registryId))) return Integer.MAX_VALUE;
        int tic = key.registryId.indexOf("#tic=");
        if (tic > 0 && registryIds.contains(key.registryId.substring(0, tic))) return Integer.MAX_VALUE;
        if (!fluids.isEmpty() && !key.isFluid() && !key.isSmelteryFluid()) {
            if (!key.bulkContents().isEmpty()) return Integer.MAX_VALUE;
            ItemKeyAdapter.ContainedFluidInfo container = ItemKeyAdapter.resolveDiscreteContainedFluidSafe(key);
            if (container != null && fluids.contains(container.fluidName)) return Integer.MAX_VALUE;
        }
        return limits.getOrDefault(key, 0);
    }

    private boolean observationsChanged(Map<ItemKey, Integer> before, Map<ItemKey, Integer> now) {
        if (watchesTools && !ItemKey.observedUses(before, key -> limit(key) > 0)
                .equals(ItemKey.observedUses(now, key -> limit(key) > 0))) return true;
        return !fluids.isEmpty() && !ItemKey.observedCells(before, key -> limit(key) > 0)
                .equals(ItemKey.observedCells(now, key -> limit(key) > 0));
    }

    /** 只看需求是否跨过够用的界线，避免每增加一个原料就重新求整棵树。 */
    public boolean crossedThreshold(Map<ItemKey, Integer> before, Map<ItemKey, Integer> now) {
        if (observationsChanged(before, now)) return true;
        for (Map.Entry<ItemKey, Integer> e : limits.entrySet()) {
            ItemKey key = e.getKey();
            int old = before.getOrDefault(key, 0), current = now.getOrDefault(key, 0);
            if (old == current) continue;
            if ((old >= e.getValue()) != (current >= e.getValue())) return true;
            Set<Integer> earlier = earlierLimits.get(key);
            if (earlier != null) {
                for (int need : earlier) if ((old >= need) != (current >= need)) return true;
            }
        }
        return false;
    }

    /** 缺料树只展示一条路线。仓库新增物品种类时，允许界面再找一次其他可行路线。 */
    public boolean hasNewSource(Map<ItemKey, Integer> before, Map<ItemKey, Integer> now) {
        if (!hasShortage || before == now) return false;
        for (Map.Entry<ItemKey, Integer> e : now.entrySet()) {
            if (e.getValue() > 0 && before.getOrDefault(e.getKey(), 0) == 0 && limit(e.getKey()) == 0) return true;
        }
        return false;
    }

    /** 也检查从无到有的中间件和矿辞替代项，不依赖物品在 Map 中的排列顺序。 */
    public boolean same(Map<ItemKey, Integer> before, Map<ItemKey, Integer> now) {
        if (before == now) return true;
        if (unknownDemand) return ItemKey.sameObservedStock(before, now);
        if (observationsChanged(before, now)) return false;
        for (Map.Entry<ItemKey, Integer> e : before.entrySet()) {
            int old = e.getValue(), current = now.getOrDefault(e.getKey(), 0);
            if (old != current && Math.min(old, current) < limit(e.getKey())) return false;
        }
        for (Map.Entry<ItemKey, Integer> e : now.entrySet()) {
            if (e.getValue() > 0 && !before.containsKey(e.getKey()) && limit(e.getKey()) > 0) return false;
        }
        return true;
    }
}
