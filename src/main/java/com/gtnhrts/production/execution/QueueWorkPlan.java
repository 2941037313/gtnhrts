package com.gtnhrts.production.execution;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlan.PlannedStage;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.production.lines.ProductionLine;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/** 按排队顺序求解，每份现货只能用一次。共享烧炼只改变本次执行计划，不改样板、数量或历史。 */
final class QueueWorkPlan {
    record Order(String id, ItemKey target, int count, Map<String, String> pins) {
        Order { pins = Map.copyOf(pins); }
    }

    record Work(Order order, ProductionPlan original, ProductionPlan execution) {
        Work withStages(List<PlannedStage> stages) {
            return new Work(order, original, ProductionPlan.ok(original.target, original.targetCount, stages,
                    original.baseResourcesUsed, original.initialStockSnapshot, original.rootTree,
                    original.fluidCellBootstrapStageIndex));
        }
    }

    static List<Work> plan(List<Order> orders, Map<ItemKey, Integer> stock,
                           BiFunction<Order, Map<ItemKey, Integer>, ProductionPlan> solve) {
        List<Work> work = new ArrayList<>();
        var remaining = new LinkedHashMap<>(stock);
        for (Order order : orders) {
            ProductionPlan plan;
            try {
                plan = solve.apply(order, new LinkedHashMap<>(remaining));
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException | LinkageError error) {
                GtnhRtsMod.LOG.error("Could not plan queued order " + order.target, error);
                plan = ProductionPlan.fail(order.target, order.count, new LinkedHashMap<>(remaining),
                        List.of(), null, RtsI18n.zhEn("无法规划该配方", "Could not plan this recipe"));
            }
            if (plan.success) ProductionQueue.reservePlan(remaining, plan);
            else ProductionQueue.deductBaseResources(remaining, reservedForShortage(plan));
            work.add(new Work(order, plan, plan));
        }
        return List.copyOf(work);
    }

    static Map<ItemKey, Integer> reservedForShortage(ProductionPlan plan) {
        Map<ItemKey, Integer> reserve = new LinkedHashMap<>();
        if (plan != null && plan.rootTree != null) {
            for (var child : plan.rootTree.children) keepStock(child, reserve);
        }
        return reserve;
    }

    private static void keepStock(RecipeTreeNode node, Map<ItemKey, Integer> reserve) {
        int actual = node.fromStockCount;
        if (actual > 0 && !node.catalyst && node.item != null) reserve.merge(node.item, actual, StageSupplies::add);
        for (var child : node.children) keepStock(child, reserve);
    }

    /** 只对尚未投料的计划做变换。后单的消费者仍须等到实收后，按扣除前单预留的实际库存派发。 */
    static List<Work> combine(List<Work> planned) {
        List<Work> work = new ArrayList<>(planned);
        for (int i = 0; i < work.size(); i++) {
            if (!eligible(work.get(i).execution)) continue;
            for (int j = i + 1; j < work.size(); j++) {
                if (!eligible(work.get(j).execution)) continue;
                while (joinOne(work, i, j)) {
                    // 每次至少从后单移出一道高炉工序。重新查找下一种锭的下标。
                }
            }
        }
        return List.copyOf(work);
    }

    private static boolean eligible(ProductionPlan plan) {
        return plan.success && plan.stages.stream().anyMatch(s -> furnace(plan, s));
    }

    private static boolean furnace(ProductionPlan plan, PlannedStage s) {
        return s.stageIndex > plan.fluidCellBootstrapStageIndex && s.station != null && s.station.isBlastFurnace()
                && ProductionLine.Setup.AUTO.equals(s.station.setup)
                && !s.recipe.primaryOutput.isFluid() && !s.recipe.primaryOutput.matches(plan.target)
                && s.recipe.outputChance == 10000 && !s.recipe.hasChancedInputs() && s.batches > 0
                && plan.stages.stream().anyMatch(next -> next.consumedInputs.containsKey(s.recipe.primaryOutput));
    }

    private static boolean compatible(PlannedStage a, PlannedStage b) {
        if (!a.recipe.recipeId.equals(b.recipe.recipeId) || !a.recipe.primaryOutput.equals(b.recipe.primaryOutput)
                || a.recipe.requiredCircuit != b.recipe.requiredCircuit || !a.requiredTools.equals(b.requiredTools)
                || a.batches <= 0 || b.batches <= 0 || (long) a.batches + b.batches > Integer.MAX_VALUE
                || (long) a.expectedOutputCount + b.expectedOutputCount > Integer.MAX_VALUE
                || !a.consumedInputs.keySet().equals(b.consumedInputs.keySet())) return false;
        for (var e : a.consumedInputs.entrySet()) {
            long other = b.consumedInputs.get(e.getKey());
            if (other + e.getValue() > Integer.MAX_VALUE || other * a.batches != (long) e.getValue() * b.batches)
                return false;
        }
        return true;
    }

    private static boolean joinOne(List<Work> work, int first, int later) {
        var lead = work.get(first);
        var tail = work.get(later);
        for (var a : lead.execution.stages) {
            if (!furnace(lead.execution,a)) continue;
            for (var b : tail.execution.stages) {
                if (!furnace(tail.execution,b) || !compatible(a,b)) continue;
                Set<Integer> inputs = new LinkedHashSet<>();
                if (!collectInputs(tail.execution, b, inputs)) continue;
                // 不拆走另一条独立支路也要用的前置工序。
                if (tail.execution.stages.stream().anyMatch(s -> s != b && !inputs.contains(s.stageIndex)
                        && s.dependsOn.stream().anyMatch(inputs::contains))) continue;
                var aCool = cooling(lead.execution,a);
                var bCool = cooling(tail.execution,b);
                boolean cool = aCool != null && bCool != null && compatible(aCool,bCool);
                var combined = new ArrayList<PlannedStage>();
                Map<Integer,Integer> own = new LinkedHashMap<>(), moved = new LinkedHashMap<>();
                for (var step : lead.execution.stages) {
                    if (step == a) {
                        for (var input : tail.execution.stages) if (inputs.contains(input.stageIndex)) {
                            append(combined, moved, input, null, Map.of());
                        }
                        append(combined, own, a, b, moved);
                    } else if (cool && step == aCool) {
                        append(combined, own, step, bCool, Map.of());
                    } else append(combined, own, step, null, Map.of());
                }
                var rest = new ArrayList<PlannedStage>();
                var kept = new LinkedHashMap<Integer,Integer>();
                for (var s : tail.execution.stages) {
                    if (s == b || inputs.contains(s.stageIndex) || cool && s == bCool) continue;
                    append(rest, kept, s, null, Map.of());
                }
                if (rest.isEmpty()) continue;
                work.set(first,lead.withStages(combined));
                work.set(later,tail.withStages(rest));
                return true;
            }
        }
        return false;
    }

    private static boolean collectInputs(ProductionPlan plan, PlannedStage s, Set<Integer> collected) {
        for (int dep : s.dependsOn) {
            if (dep <= plan.fluidCellBootstrapStageIndex || dep >= s.stageIndex) return false;
            if (!collected.add(dep)) continue;
            var input = plan.stages.get(dep);
            if (input.recipe.primaryOutput.matches(plan.target) || input.recipe.outputChance != 10000
                    || input.recipe.hasChancedInputs() || !collectInputs(plan,input,collected)) return false;
        }
        return true;
    }

    /** 热锭唯一去向为同一冷冻配方时连冷却一起做，避免后单再搬运一遍热锭。 */
    private static PlannedStage cooling(ProductionPlan plan, PlannedStage furnace) {
        PlannedStage result = null;
        for (var next : plan.stages) {
            if (!next.consumedInputs.containsKey(furnace.recipe.primaryOutput)) continue;
            if (result != null || !next.dependsOn.equals(Set.of(furnace.stageIndex)) || next.consumedInputs.size() != 1
                    || next.recipe.primaryOutput.matches(plan.target) || next.recipe.outputChance != 10000
                    || next.recipe.hasChancedInputs() || next.recipe.machineId == null
                    || !next.recipe.machineId.replace("_","").toLowerCase(java.util.Locale.ROOT).contains("vacuumfreezer"))
                return null;
            result = next;
        }
        return result;
    }

    private static void append(List<PlannedStage> out, Map<Integer,Integer> remap, PlannedStage stage,
                               PlannedStage extra, Map<Integer,Integer> imported) {
        var deps = new LinkedHashSet<Integer>();
        for (int dep : stage.dependsOn) if (remap.containsKey(dep)) deps.add(remap.get(dep));
        var inputs = new LinkedHashMap<>(stage.consumedInputs);
        int batches = stage.batches, expected = stage.expectedOutputCount;
        if (extra != null) {
            for (int dep : extra.dependsOn) if (imported.containsKey(dep)) deps.add(imported.get(dep));
            extra.consumedInputs.forEach((key, count) -> inputs.merge(key, count, Math::addExact));
            batches += extra.batches;
            expected += extra.expectedOutputCount;
        }
        remap.put(stage.stageIndex,out.size());
        out.add(new PlannedStage(out.size(),stage.recipe,stage.station,batches,expected,inputs,stage.requiredTools,deps));
    }
}
