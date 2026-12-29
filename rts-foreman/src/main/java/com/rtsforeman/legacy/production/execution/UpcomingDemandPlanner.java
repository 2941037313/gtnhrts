package com.rtsforeman.legacy.production.execution;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 自动合成跨阶段顺路预取（piggyback）的纯需求归集逻辑。
 *
 * <p>P0 口径：future/upcoming need = 未完成且未运行 stage 的净配方输入 + 必需工具
 * + 站点耗材（未启动 stage 的估算燃料、可复用维护工具/炼药锅水桶）
 * + 运行中 stage 的剩余 top-up 需求。所有 key 只计入“当前选中箱确实有库存”的部分，
 * 其余需求继续交给 sticky 多箱取物补齐。</p>
 *
 * <p>本类不读取 Minecraft 世界/玩家状态，便于单测；世界读取与候选燃料排序在
 * {@link StageSupplies} 与 {@link ProductionJob} 中完成。</p>
 */
final class UpcomingDemandPlanner {
    /** future 扫描阶段数上限，避免超大计划在单次预取里展开过多远期需求。 */
    static final int MAX_FUTURE_STAGES_SCANNED = 30;

    /** 解析 stage 某输入键的净需求（扣除目标单方块常备流体等），由调用方注入。 */
    @FunctionalInterface
    interface NetNeedResolver {
        int netNeed(ProductionPlan.PlannedStage stage, ItemKey key, int rawNeed);
    }

    /** 一次顺路预取计算所需的只读视图。 */
    static final class DemandContext {
        final List<ProductionPlan.PlannedStage> stages;
        final boolean[] completed;
        final Map<Integer, ActiveMachineRun> runningStages;
        final NetNeedResolver netNeed;
        /** 就绪（依赖已完成/运行中）未启动原版熔炉的燃料需求（已按随身携带燃料调整，可直接交给 alreadyHave 抵扣）。 */
        final Map<ItemKey, Integer> nearReadyFuelDemand;
        /** 尚未就绪的远期原版熔炉燃料需求（同上，已按随身燃料调整；与就绪部分互斥，不会重复累加）。 */
        final Map<ItemKey, Integer> futureFuelDemand;
        /** 未启动站点的可复用耗材（维护工具、炼药锅水桶）：多 stage 取最大值，不重复累加。 */
        final Map<Integer, Map<ItemKey, Integer>> sharedStationSupplies;
        /** 运行中机器经 {@link StageSupplies#topUpRequirements(ActiveMachineRun)} 限流后的剩余 top-up。 */
        final Map<Integer, Map<ItemKey, Integer>> runningTopUps;
        final Map<ItemKey, Integer> chestStock;

        DemandContext(List<ProductionPlan.PlannedStage> stages,
                      boolean[] completed,
                      Map<Integer, ActiveMachineRun> runningStages,
                      NetNeedResolver netNeed,
                      Map<ItemKey, Integer> nearReadyFuelDemand,
                      Map<ItemKey, Integer> futureFuelDemand,
                      Map<Integer, Map<ItemKey, Integer>> sharedStationSupplies,
                      Map<Integer, Map<ItemKey, Integer>> runningTopUps,
                      Map<ItemKey, Integer> chestStock) {
            this.stages = stages;
            this.completed = completed;
            this.runningStages = runningStages != null ? runningStages : java.util.Collections.emptyMap();
            this.netNeed = netNeed != null ? netNeed : (stage, key, rawNeed) -> Math.max(0, rawNeed);
            this.nearReadyFuelDemand = nearReadyFuelDemand != null
                    ? nearReadyFuelDemand : java.util.Collections.emptyMap();
            this.futureFuelDemand = futureFuelDemand != null
                    ? futureFuelDemand : java.util.Collections.emptyMap();
            this.sharedStationSupplies = sharedStationSupplies != null
                    ? sharedStationSupplies : java.util.Collections.emptyMap();
            this.runningTopUps = runningTopUps != null ? runningTopUps : java.util.Collections.emptyMap();
            this.chestStock = chestStock != null ? chestStock : java.util.Collections.emptyMap();
        }
    }

    private UpcomingDemandPlanner() {}

    /**
     * P0 放宽后的顺路预取门：只要本箱已经能拿到当前 stage 的部分物料（{@code batchList} 非空），
     * 就允许把本箱能供的未来需求并入，不再要求当前 stage 的缺口被当前箱全部覆盖；
     * 未覆盖的当前缺口仍由 {@code stickyFetchStageIdx} 继续从其它箱补齐。
     * {@code batchList} 为空时不会产生无意义的取物动作。
     */
    static boolean shouldPiggybackPreFetch(Map<ItemKey, Integer> batchList) {
        return batchList != null && !batchList.isEmpty();
    }

    /**
     * 顺路预取的安全边界：水/空桶类仍只服务当前 stage；无隔热时高温/深冷物品一律不提前预取。
     * （P0 不改变现有热物品/水桶策略，仅把它们集中到这一处可单测的判定里。）
     */
    static boolean piggybackEligibleKey(ItemKey key) {
        return key != null
                && !ProductionJob.fetchOnlyForCurrentStage(key)
                && !HotItemSafetyHelper.isHotKey(key);
    }

    /**
     * 归集 upcoming/预取需求（对应原 {@code accumulateUpcomingDemand}）：
     * 未运行 stage 的配方输入/工具/站点耗材 + 运行中 stage 的 top-up + 原版炉燃料。
     *
     * @param readyOrRunningDepsOnly true 时只统计“依赖均已完成或运行中”的就绪 stage，并并入运行中 top-up；
     *                               false 时统计其余远期 stage（燃料总量已整体归入就绪 pass，避免重复累加）。
     */
    static Map<ItemKey, Integer> accumulateUpcomingDemand(DemandContext ctx,
                                                          int primaryStageIdx,
                                                          boolean readyOrRunningDepsOnly) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        if (ctx == null || ctx.stages == null || ctx.completed == null || ctx.chestStock.isEmpty()) {
            return out;
        }
        int stagesAdded = 0;
        for (int i = 0; i < ctx.stages.size(); i++) {
            if (ctx.completed[i] || ctx.runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = ctx.stages.get(i);
            boolean nearReady = true;
            for (int dep : s.dependsOn) {
                if (dep >= 0 && dep < ctx.completed.length
                        && !ctx.completed[dep] && !ctx.runningStages.containsKey(dep)) {
                    nearReady = false;
                    break;
                }
            }
            if (readyOrRunningDepsOnly != nearReady) continue;
            if (!readyOrRunningDepsOnly && stagesAdded >= MAX_FUTURE_STAGES_SCANNED) break;

            boolean matchedAny = false;
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                ItemKey key = req.getKey();
                int raw = req.getValue() != null ? req.getValue() : 0;
                if (key == null || raw <= 0 || key.isSmelteryFluid() || !piggybackEligibleKey(key)) continue;
                int netReq = ctx.netNeed.netNeed(s, key, raw);
                if (netReq <= 0) continue;
                if (StorageCapacity.countMatching(ctx.chestStock, key) > 0) {
                    out.merge(key, netReq, Integer::sum);
                    matchedAny = true;
                }
            }
            for (ItemKey tool : s.requiredTools) {
                if (!piggybackEligibleKey(tool)) continue;
                if (StorageCapacity.countMatching(ctx.chestStock, tool) > 0) {
                    out.putIfAbsent(tool, 1);
                    matchedAny = true;
                }
            }
            if (addSharedStationSupplyDemand(ctx, i, out)) {
                matchedAny = true;
            }
            if (matchedAny && i != primaryStageIdx) {
                stagesAdded++;
            }
        }
        if (readyOrRunningDepsOnly) {
            addRunningTopUpDemand(ctx, out);
            addFuelDemand(ctx.nearReadyFuelDemand, ctx.chestStock, out);
        } else {
            addFuelDemand(ctx.futureFuelDemand, ctx.chestStock, out);
        }
        return out;
    }

    /**
     * 把已在本次取物清单里的物料，按后续所有未完成 stage（含运行中 top-up 与站点燃料）的总额外需求扩充
     * （对应原 {@code accumulateUpcomingDemandForExistingKeys}）。
     * 燃料与 top-up 的 key 只有在“当前箱有库存且与既有键匹配”时才并入。
     */
    static Map<ItemKey, Integer> accumulateUpcomingDemandForExistingKeys(DemandContext ctx,
                                                                        Set<ItemKey> existingKeys) {
        Map<ItemKey, Integer> out = new LinkedHashMap<>();
        if (ctx == null || ctx.stages == null || ctx.completed == null || ctx.chestStock.isEmpty()
                || existingKeys == null || existingKeys.isEmpty()) {
            return out;
        }
        for (int i = 0; i < ctx.stages.size(); i++) {
            if (ctx.completed[i] || ctx.runningStages.containsKey(i)) continue;
            ProductionPlan.PlannedStage s = ctx.stages.get(i);
            for (Map.Entry<ItemKey, Integer> req : s.consumedInputs.entrySet()) {
                int raw = req.getValue() != null ? req.getValue() : 0;
                if (raw <= 0 || req.getKey() == null || !piggybackEligibleKey(req.getKey())) continue;
                int netReq = ctx.netNeed.netNeed(s, req.getKey(), raw);
                if (netReq <= 0) continue;
                ItemKey target = findExistingKey(existingKeys, req.getKey(), ctx.chestStock);
                if (target != null) {
                    out.merge(target, netReq, Integer::sum);
                }
            }
            Map<ItemKey, Integer> shared = ctx.sharedStationSupplies.get(i);
            if (shared != null && !shared.isEmpty()) {
                for (Map.Entry<ItemKey, Integer> e : shared.entrySet()) {
                    ItemKey key = e.getKey();
                    int amount = e.getValue() != null ? e.getValue() : 0;
                    if (amount <= 0 || !piggybackEligibleKey(key)) continue;
                    ItemKey target = findExistingKey(existingKeys, key, ctx.chestStock);
                    if (target != null) {
                        out.merge(target, amount, Math::max);
                    }
                }
            }
        }
        for (Map<ItemKey, Integer> topUp : ctx.runningTopUps.values()) {
            addExistingKeyDemand(out, existingKeys, ctx.chestStock, topUp, true);
        }
        addExistingKeyDemand(out, existingKeys, ctx.chestStock, ctx.nearReadyFuelDemand, true);
        addExistingKeyDemand(out, existingKeys, ctx.chestStock, ctx.futureFuelDemand, true);
        return out;
    }

    private static boolean addSharedStationSupplyDemand(DemandContext ctx, int stageIdx,
                                                        Map<ItemKey, Integer> out) {
        Map<ItemKey, Integer> shared = ctx.sharedStationSupplies.get(stageIdx);
        if (shared == null || shared.isEmpty()) return false;
        boolean matched = false;
        for (Map.Entry<ItemKey, Integer> e : shared.entrySet()) {
            ItemKey key = e.getKey();
            int amount = e.getValue() != null ? e.getValue() : 0;
            if (amount <= 0 || !piggybackEligibleKey(key)) continue;
            if (StorageCapacity.countMatching(ctx.chestStock, key) > 0) {
                // 可复用工具/水桶多 stage 共享一件，取最大值而不是相加。
                out.merge(key, amount, Math::max);
                matched = true;
            }
        }
        return matched;
    }

    private static void addRunningTopUpDemand(DemandContext ctx, Map<ItemKey, Integer> out) {
        if (ctx.runningTopUps.isEmpty()) return;
        for (Map.Entry<Integer, Map<ItemKey, Integer>> runEntry : ctx.runningTopUps.entrySet()) {
            Map<ItemKey, Integer> needs = runEntry.getValue();
            if (needs == null || needs.isEmpty()) continue;
            for (Map.Entry<ItemKey, Integer> e : needs.entrySet()) {
                ItemKey key = e.getKey();
                int amount = e.getValue() != null ? e.getValue() : 0;
                if (amount <= 0 || !piggybackEligibleKey(key)) continue;
                if (StorageCapacity.countMatching(ctx.chestStock, key) > 0) {
                    out.merge(key, amount, Integer::sum);
                }
            }
        }
    }

    private static void addFuelDemand(Map<ItemKey, Integer> fuelDemand, Map<ItemKey, Integer> chestStock,
                                      Map<ItemKey, Integer> out) {
        if (fuelDemand == null || fuelDemand.isEmpty()) return;
        for (Map.Entry<ItemKey, Integer> e : fuelDemand.entrySet()) {
            ItemKey key = e.getKey();
            int amount = e.getValue() != null ? e.getValue() : 0;
            if (amount <= 0 || !piggybackEligibleKey(key)) continue;
            if (StorageCapacity.countMatching(chestStock, key) > 0) {
                out.merge(key, amount, Integer::sum);
            }
        }
    }

    private static void addExistingKeyDemand(Map<ItemKey, Integer> out, Set<ItemKey> existingKeys,
                                             Map<ItemKey, Integer> chestStock,
                                             Map<ItemKey, Integer> demand, boolean sum) {
        if (demand == null || demand.isEmpty()) return;
        for (Map.Entry<ItemKey, Integer> e : demand.entrySet()) {
            ItemKey key = e.getKey();
            int amount = e.getValue() != null ? e.getValue() : 0;
            if (amount <= 0 || !piggybackEligibleKey(key)) continue;
            ItemKey target = findExistingKey(existingKeys, key, chestStock);
            if (target == null) continue;
            if (sum) {
                out.merge(target, amount, Integer::sum);
            } else {
                out.merge(target, amount, Math::max);
            }
        }
    }

    /** 在既有取物键里找到能由 {@code demandKey}（及其当前箱库存）对应的键；找不到返回 null。 */
    private static ItemKey findExistingKey(Set<ItemKey> existingKeys, ItemKey demandKey,
                                           Map<ItemKey, Integer> chestStock) {
        if (existingKeys == null || demandKey == null || chestStock == null || chestStock.isEmpty()) return null;
        for (ItemKey existing : existingKeys) {
            if (existing == null) continue;
            if (!demandKey.matches(existing) && !existing.matches(demandKey)) continue;
            if (StorageCapacity.countMatching(chestStock, existing) > 0) {
                return existing;
            }
        }
        return null;
    }
}
