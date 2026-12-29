package com.gtnhrts.production.recipe;

import com.gtnhrts.production.recipe.ProductionPlanner.ChancedRecipePriorityPolicy;
import com.gtnhrts.production.recipe.ProductionPlanner.RodPriorityPolicy;
import com.gtnhrts.production.recipe.RecipeSearch.RawStage;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class RecipeSelection {
    private RecipeSelection() {}

    /** 按投产顺序统计实际工序。连续使用同一个背包或同一台机器不需要转场。 */
    static final class RouteWork {
        int changes;
        int steps;
        int washes;
        long ticks;
        boolean usesSmeltery;
        boolean usesSingleUse;
        private BlockPos3 previous;

        void add(RecipeStep recipe, WorldStation station, int batches) {
            BlockPos3 location = station == null ? null : station.pos;
            if (steps > 0 && !java.util.Objects.equals(previous, location)) changes++;
            previous = location;
            steps++;
            if (recipe.kind == RecipeStep.Kind.CAULDRON_WASH) washes++;
            usesSmeltery |= recipe.isTinkersSmelteryRecipe();
            usesSingleUse |= recipe.usesDisposableTool();
            ticks += WorldStation.estimateDurationTicksOn(station, recipe, batches);
        }
    }

    /** 实算只对初始库存计价。木浆、压缩板等内部产物不按一份原料重复收费。 */
    static final class OrderCost implements Comparable<OrderCost> {
        final boolean usesSmeltery;
        final boolean usesSingleUse;
        private final double material;
        private final RouteWork work;
        private final boolean fallback;

        OrderCost(double material, RouteWork work, boolean fallback) {
            this.material = material;
            this.work = work;
            this.usesSmeltery = work.usesSmeltery;
            this.usesSingleUse = work.usesSingleUse;
            this.fallback = fallback;
        }

        static OrderCost estimate(CandidateOption option) {
            var step = option.recipe;
            int runs = ChancedRecipePriorityPolicy.computeInitialChancedBatches(option.batches, step.outputChance);
            var work = new RouteWork();
            work.add(step, option.station, runs);
            return new OrderCost(step.materialCostPerBatch() * runs, work, option.fallback());
        }

        static OrderCost forChain(double material, List<RawStage> stages) {
            var work = new RouteWork();
            boolean fallback = false;
            for (RawStage stage : stages) {
                work.add(stage.recipe, stage.station, stage.batches);
                fallback |= stage.fallback;
            }
            return new OrderCost(material, work, fallback);
        }

        /** 换一种库存去加工已经有的组件，并不能靠原料件数较少证明更省。
         * 只有耗用相同来源的材料时，额外加工才可直接用产率与已有路线比较。 */
        boolean improvesRoute(OrderCost incumbent, Set<ItemKey> inputs, Set<ItemKey> previousInputs) {
            if (usesSingleUse == incumbent.usesSingleUse && usesSmeltery == incumbent.usesSmeltery
                    && fallback == incumbent.fallback && work.steps > incumbent.work.steps
                    && !previousInputs.containsAll(inputs)) return false;
            return compareTo(incumbent) < 0;
        }

        @Override
        public int compareTo(OrderCost other) {
            int cmp = Boolean.compare(usesSingleUse, other.usesSingleUse);
            if (cmp == 0) cmp = Boolean.compare(usesSmeltery, other.usesSmeltery);
            if (cmp == 0) cmp = Boolean.compare(fallback, other.fallback);
            if (cmp == 0) cmp = Double.compare(material, other.material);
            if (cmp == 0) cmp = Integer.compare(work.washes, other.work.washes);
            if (cmp == 0) cmp = Integer.compare(work.changes, other.work.changes);
            if (cmp == 0) cmp = Integer.compare(work.steps, other.work.steps);
            if (cmp == 0) cmp = Long.compare(work.ticks, other.work.ticks);
            return cmp;
        }
    }

    static final class CandidateOption {
        final RecipeStep recipe;
        final WorldStation station;
        final int batches;
        int stockReadiness;
        double unitCost = Double.POSITIVE_INFINITY;
        int feedReadiness;
        int backwardRank;
        int pinRank;
        int chiselRank = 1;
        int chiselStock = -1;
        boolean stockedBaseReady;
        boolean unstockedRemelt;
        boolean needsFluidPreparation;
        OrderCost cost;
        boolean readyFromStock;
        final boolean usesSingleUse;
        boolean untracedInput;
        int materialDepth;
        boolean primitiveFallback;
        boolean directFluidFeed;
        RecipeDirection.Source source = RecipeDirection.Source.PRODUCTION;
        double materialForOrder;
        int questScore;
        final int reachDepth;

        boolean fallback() {
            return primitiveFallback || needsFluidPreparation || unstockedRemelt || recipe.isRecycle
                    || recipe.outputChance < 10000;
        }

        CandidateOption(RecipeStep recipe, WorldStation station, int batches, int reachDepth) {
            this.recipe = recipe;
            this.usesSingleUse = recipe.usesDisposableTool();
            this.station = station;
            this.batches = batches;
            this.reachDepth = reachDepth;
        }
    }

    /** Stable sort retains the existing ordering for equal or unknown prices. */
    static void preferCost(List<CandidateOption> options, RecipeCostGraph graph, Map<ItemKey, Integer> stock) {
        for (var option : options) {
            if (option.station == null && !ProductionPlanner.canRunByHand(option.recipe.kind)) continue;
            if (option.recipe.kind == RecipeStep.Kind.PASSIVE_LINE) option.unitCost = 0;
            else if (graph != null) option.unitCost = graph.quote(option.recipe, stock, option.batches);
        }
        options.sort(java.util.Comparator.comparingDouble(o -> o.unitCost));
    }

    /** 只用于打破所有业务优先级相同的平局。GT 和工作台按枚举顺序生成的编号不代表配方身份。 */
    static int compareStable(CandidateOption left, CandidateOption right) {
        RecipeStep a = left.recipe;
        RecipeStep b = right.recipe;
        if (a == b) return 0;
        int cmp = a.machineId.compareTo(b.machineId);
        if (cmp == 0) cmp = a.kind.compareTo(b.kind);
        if (cmp == 0) cmp = a.primaryOutput.canonicalKey().compareTo(b.primaryOutput.canonicalKey());
        if (cmp == 0) cmp = Integer.compare(a.requiredCircuit, b.requiredCircuit);
        if (cmp == 0) cmp = PinnedRecipeSpec.stableRecipeId(a.recipeId).compareTo(PinnedRecipeSpec.stableRecipeId(b.recipeId));
        if (cmp != 0) return cmp;
        // 只在同一来源仍无法区分时读取配方自身缓存的内容签名。
        return a.successfulRouteSignature().compareTo(b.successfulRouteSignature());
    }

    /** 仅在已有完整结果后跳过严格不划算的备选。同机、同产物、每种固定原料都不少且耗时不短。
     * 含返还物、可变材料、概率、不同电路时不能这样推断。 */
    static boolean redundantAfterSuccess(CandidateOption chosen, CandidateOption next) {
        RecipeStep a = chosen.recipe, b = next.recipe;
        if (a.kind != b.kind || chosen.station != next.station || !a.machineId.equals(b.machineId)
                || a.requiredCircuit != b.requiredCircuit || a.durationTicks > b.durationTicks
                || a.primaryOutputCount != b.primaryOutputCount || !a.primaryOutput.equals(b.primaryOutput)
                || a.inputs.size() != b.inputs.size() || !a.extraOutputs.isEmpty() || !b.extraOutputs.isEmpty()
                || a.outputChance != 10000 || b.outputChance != 10000 || chosen.fallback()) return false;
        for (int i = 0; i < a.inputs.size(); i++) {
            IngredientSpec left = a.inputs.get(i), right = b.inputs.get(i);
            if (left.nonConsumed || right.nonConsumed || left.isProgrammedCircuit || right.isProgrammedCircuit
                    || left.consumptionChance != 10000 || right.consumptionChance != 10000
                    || left.hasMaterialChoice() || !left.alternatives.equals(right.alternatives)
                    || left.count > right.count) return false;
        }
        return true;
    }

    /** 两种炉都能接单才调整顺序。单炉、缺炉温或缺仓室的候选仍按原规则处理。 */
    static void preferIndustrialFurnace(List<CandidateOption> options) {
        boolean industrialAvailable = options.stream().anyMatch(o -> o.station != null
                && "gt.recipe.blastfurnace".equals(o.recipe.machineId)
                && !o.recipe.isRecycle && o.recipe.outputChance >= 10000 && o.recipe.primaryOutputSlotIndex == 0);
        if (!industrialAvailable) return;
        for (CandidateOption option : options) {
            option.primitiveFallback = option.station != null
                    && "gt.recipe.primitiveblastfurnace".equals(option.recipe.machineId);
        }
    }

    static int effectiveDepth(CandidateOption opt) {
        int rd = opt.reachDepth;
        // 可达深度不反映数量。库存里只有 1 个青铜粉也可能让需要 32 个的配方显示为一步可达。
        // 材料不足时降低这条路线的优先级。
        if (rd <= 1 && opt.stockReadiness < 140) {
            rd = rd + 1;
        }
        if (opt.recipe.isMachineRecipe()) return rd;
        // 凿子雕琢是一键直接转换，不应将其排在“圆石 -> 烧石头 -> 锻造锤”循环之后。
        if (opt.recipe.kind == RecipeStep.Kind.CHISEL) return rd;
        // 优先选用 GT 机器（如 GT 挤压机 / 流体固化机 / 合金炉 / LV 离心机），而非匠魂冶炼炉/浇筑台或炼药锅
        if (opt.recipe.isTinkersSmelteryRecipe()) return rd + 2;
        return rd + 1;
    }

    static boolean matchesAnyVisiting(ItemKey key, Set<ItemKey> visiting) {
        if (key == null || visiting == null || visiting.isEmpty()) return false;
        for (ItemKey v : visiting) {
            if (v == null) continue;
            if (key.equals(v)) return true;
            // 某个子类型正在搜索时，其他子类型仍然可以使用，不能连同通配符一起排除。
            if (key.meta != ItemKey.WILDCARD_META && key.matches(v)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 若 {@code step} 存在某项消耗性配料，其所有可选替代项全部位于当前活动递归栈（{@code visiting}）上，
     * 则返回 true —— 同时剪除直接递归死循环（铁板 -> 铁锭 -> 铁板）与依赖库存的自循环
     * （圆石 -> 锻造锤敲石头 -> 熔炉烧库存圆石）。
     */
    static boolean hasImmediateCycleInput(RecipeStep step, Set<ItemKey> visiting) {
        if (visiting == null || visiting.isEmpty()) return false;
        for (IngredientSpec spec : step.inputs) {
            if (spec.isProgrammedCircuit || spec.nonConsumed || spec.alternatives.isEmpty()) continue;
            boolean allVisiting = true;
            for (ItemKey alt : spec.alternatives) {
                if (!matchesAnyVisiting(alt, visiting)) {
                    allVisiting = false;
                    break;
                }
            }
            if (allVisiting) return true;
        }
        return false;
    }

    /** 比较每单位产物的材料消耗，同时考虑可用的副产物。 */
    static int yieldPenalty(CandidateOption opt) {
        if (opt == null || opt.recipe == null) return 0;
        double costPerOut = Math.min(8.0, Math.max(0.0, opt.recipe.consumedInputsPerOutput()));
        // 浇铸用的流体按体积计量，不能直接按物品个数比较成本。
        if (opt.recipe.isTinkersSmelteryRecipe()) {
            costPerOut = Math.min(1.5, costPerOut);
        }
        // 合金配方的多种输入是正常用量。缺少金属粒时，不能给压粒成锭的路线同样的优先级。
        int alloyBonus = 0;
        if ("gt.recipe.alloysmelter".equals(opt.recipe.machineId)
                && !isUnstockedNuggetRepackAlloySmelterStep(opt.recipe, opt.stockReadiness)) {
            costPerOut = Math.min(1.5, costPerOut);
            alloyBonus = 30;
        }
        int rodBonus = 0;
        boolean isRodOut = RodPriorityPolicy.isRodTypeTarget(opt.recipe.primaryOutput);
        if (isRodOut && "gt.recipe.extruder".equals(opt.recipe.machineId)) {
            rodBonus = 60;
        }
        int unpackPenalty = 0;
        if (opt.stockReadiness < 200 && isStorageBlockUnpack(opt.recipe)) {
            costPerOut = Math.max(1.0, costPerOut);
            unpackPenalty = 240;
        }
        int byproductBonus = (isRodOut && "gt.recipe.lathe".equals(opt.recipe.machineId))
                ? 0
                : Math.min(24, opt.recipe.extraOutputs.size() * 8);
        // 库存充足时更看重收率。
        double weight = (opt.stockReadiness >= 140 && costPerOut <= 2.5) ? 90.0 : 40.0;
        return (int) Math.round(costPerOut * weight) - byproductBonus - alloyBonus - rodBonus + unpackPenalty;
    }

    /** 判断配方是否属于回收、冶炼炉熔化、流体提取、研磨粉碎、电弧炉或锻造锤等会销毁输入物原有工装形态的破坏性工序。 */
    static boolean isDestructiveRemeltOrCrushStep(RecipeStep step) {
        if (step == null) return false;
        if (step.isRecycle || step.kind == RecipeStep.Kind.TIC_SMELTERY_MELT) return true;
        String m = step.machineId != null ? step.machineId.toLowerCase(Locale.ROOT) : "";
        return m.contains("fluidextractor") || m.contains("macerator") || m.contains("arcfurnace")
                || m.contains("extractor") || m.contains("hammer") || m.contains("pulverizer");
    }

    /**
     * 语言无关地判定物品是否为受保护的非消耗可复用工装（GT 元工具、匠魂金属铸模、GT 成品模具与压模机模头 {@code 32301..32399}、
     * AE2 压印模板及 GTNH/GT++ 模具/模头；显式排除一次性空模板与粘土模具）。
     */
    static boolean isProtectedReusableMoldShapeOrTool(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        int meta = key.meta;
        if ("gregtech:gt.metatool.01".equals(reg) || "tconstruct:metalpattern".equals(reg)) {
            return true;
        }
        // gregtech:gt.metaitem.01 32301..32399 对应全部成品可复用流体固化/合金炉模具与压模机模头（32300 为消耗性空模板除外）
        if ("gregtech:gt.metaitem.01".equals(reg) && meta >= 32301 && meta < 32400) {
            return true;
        }
        if ("appliedenergistics2:item.itemmultimaterial".equals(reg) && meta >= 13 && meta <= 21) {
            return true;
        }
        String dn = key.displayName != null ? key.displayName.toLowerCase(Locale.ROOT) : "";
        if (dn.contains("empty") || dn.contains("blank") || dn.contains("clay") || dn.contains("form")
                || dn.contains("空") || dn.contains("空白") || dn.contains("粘土")
                || dn.contains("铸形") || dn.contains("铸件")
                || reg.contains("blank") || reg.contains("clay") || reg.contains("form")) {
            return false;
        }
        if ((reg.startsWith("dreamcraft:") || reg.contains("gtplusplus"))
                && (reg.contains("mold") || reg.contains("shape"))) {
            return true;
        }
        return (meta >= 32301 && meta < 32400 && (reg.contains("mold") || reg.contains("shape")))
                || dn.contains("模具（") || dn.contains("模具(")
                || dn.contains("模头（") || dn.contains("模头(")
                || dn.startsWith("mold (") || dn.startsWith("shape (");
    }

    /** 判断物品是否属于非聚合物、非高炉热锭的标准常规金属锭（供流体固化器铸锭绕路惩罚判定使用）。 */
    static boolean isStandardMetalIngotKey(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
        String reg = key.registryId != null ? key.registryId.toLowerCase(Locale.ROOT) : "";
        if ("gregtech:gt.metaitem.01".equals(reg) && key.meta >= 11000 && key.meta < 12000) {
            // 排除橡胶锭/塑料棒/硅橡胶棒（11880 等聚合物的正统路线正是流体固化机）
            String dn = key.displayName != null ? key.displayName.toLowerCase(Locale.ROOT) : "";
            if (dn.contains("rubber") || dn.contains("plastic") || dn.contains("poly")
                    || dn.contains("橡胶") || dn.contains("塑料") || dn.contains("聚")) {
                return false;
            }
            for (String tag : key.oreTags) {
                if (tag != null && InGameRecipeSource.isPolymerOrRubberFluidName(tag)) {
                    return false;
                }
            }
            return true;
        }
        if ("minecraft:iron_ingot".equals(reg) || "minecraft:gold_ingot".equals(reg)) {
            return true;
        }
        for (String tag : key.oreTags) {
            if (tag != null && tag.startsWith("ingot") && !tag.startsWith("ingotHot")
                    && !InGameRecipeSource.isPolymerOrRubberFluidName(tag)) {
                return true;
            }
        }
        return false;
    }

    /** 识别当前缺乏现成金属粒库存却企图消耗 9 颗同种金属粒在合金炉压制 1 锭的反向拼锭配方（禁止误享直接合金化奖励）。 */
    private static boolean isUnstockedNuggetRepackAlloySmelterStep(RecipeStep recipe, int stockReadiness) {
        if (recipe == null || stockReadiness >= 180 || recipe.consumedInputsPerOutput() < 8.0) {
            return false;
        }
        int consumedSpecs = 0;
        for (IngredientSpec sp : recipe.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
            consumedSpecs++;
        }
        return consumedSpecs == 1;
    }

    private static boolean isStorageBlockUnpack(RecipeStep recipe) {
        if (recipe == null || recipe.primaryOutputCount < 4) return false;
        int consumedInputs = 0;
        IngredientSpec single = null;
        for (IngredientSpec sp : recipe.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
            consumedInputs += Math.max(1, sp.count);
            single = sp;
        }
        if (consumedInputs != 1 || single == null || single.alternatives.isEmpty()) return false;
        ItemKey in = single.alternatives.get(0);
        if (in.isFluid() || in.isSmelteryFluid()) return false;
        String id = in.registryId != null ? in.registryId.toLowerCase(Locale.ROOT) : "";
        String dn = in.displayName != null ? in.displayName.toLowerCase(Locale.ROOT) : "";
        if (id.contains("chisel") || id.contains("block") || id.contains("storage") || id.contains("compressed")
                || dn.contains("block") || dn.contains("块") || dn.contains("砖块")) {
            return true;
        }
        for (String tag : in.oreTags) {
            if (tag != null && tag.startsWith("block")) return true;
        }
        return false;
    }

    static List<CandidateOption> selectDiverseCandidates(List<CandidateOption> sorted, int maxTotal) {
        if (sorted.size() <= maxTotal) {
            return sorted;
        }
        // 在不同机器组之间按轮询（Round-Robin）方式抽取候选，确保每种可用机器/工作台都能公平获得早期搜索机会，
        // 同时充分用满整个 maxTotal 预算（例如工作台取完后，电解机可使用全部剩余名额）。
        Map<String, List<CandidateOption>> buckets = new LinkedHashMap<>();
        for (CandidateOption opt : sorted) {
            String mKey = opt.recipe.machineId + ":" + opt.recipe.kind;
            buckets.computeIfAbsent(mKey, k -> new ArrayList<>()).add(opt);
        }
        List<CandidateOption> selected = new ArrayList<>(maxTotal);
        int round = 0;
        while (selected.size() < maxTotal) {
            boolean addedAny = false;
            for (List<CandidateOption> bucket : buckets.values()) {
                if (round < bucket.size()) {
                    selected.add(bucket.get(round));
                    addedAny = true;
                    if (selected.size() >= maxTotal) break;
                }
            }
            if (!addedAny) break;
            round++;
        }
        Set<CandidateOption> chosen = new HashSet<>(selected);
        selected.clear();
        for (CandidateOption opt : sorted) if (chosen.contains(opt)) selected.add(opt);
        return selected;
    }

    static int kindPriority(RecipeStep.Kind kind) {
        switch (kind) {
            case GT_MACHINE:
            case ENDER_IO:
                return 0;
            case SMELTING:
                return 1;
            case CRAFTING_2X2:
                return 2;
            case TIC_STENCIL:
            case TIC_PART_BUILDER:
            case TIC_TOOL_ASSEMBLY:
            case TIC_SMELTERY_MELT:
            case TIC_SMELTERY_ALLOY:
            case TIC_CASTING_TABLE:
            case TIC_CASTING_BASIN:
            case CAULDRON_WASH:
            case WATER_FILL:
            case CHISEL:
                return 2;
            case CRAFTING_3X3:
                return 3;
            default:
                return 4;
        }
    }

    static boolean isTrivialStorageUnpackOrNuggetRecipe(RecipeStep step) {
        if (step == null || step.isMachineRecipe()) return false;
        if (step.kind != RecipeStep.Kind.CRAFTING_2X2 && step.kind != RecipeStep.Kind.CRAFTING_3X3) return false;
        int consumedSpecs = 0;
        int totalConsumedItems = 0;
        for (IngredientSpec sp : step.inputs) {
            if (sp.isProgrammedCircuit || sp.nonConsumed) continue;
            consumedSpecs++;
            totalConsumedItems += sp.count;
        }
        if (consumedSpecs == 1 && totalConsumedItems == 1 && step.primaryOutputCount == 9) {
            return true; // 1 个存储块 -> 9 个锭 / 1 个锭 -> 9 个粒（解包配方）
        }
        if (step.primaryOutputCount == 1 && (totalConsumedItems == 9 || totalConsumedItems == 4) && consumedSpecs == 1) {
            return true; // 9 个粒 -> 1 个锭 / 4 个小撮粉 -> 1 个粉（打包配方）
        }
        if (step.primaryOutputCount == 1 && totalConsumedItems == 2 && consumedSpecs == 1) {
            for (IngredientSpec sp : step.inputs) {
                if (sp.isProgrammedCircuit || sp.nonConsumed || sp.alternatives.isEmpty()) continue;
                String inReg = sp.alternatives.get(0).registryId;
                if (inReg != null && inReg.toLowerCase(Locale.ROOT).contains("slab")) {
                    return true; // 2 个半砖（如 SearedSlab@1）回拼 1 个整砖块（Smeltery@4）
                }
            }
        }
        if (step.primaryOutputCount == 1 && consumedSpecs == 9 && totalConsumedItems == 9) {
            // 9 个相同金属粒/小撮粉摆满 3x3 合成 1 个锭/粉
            ItemKey first = step.inputs.get(0).alternatives.isEmpty() ? null : step.inputs.get(0).alternatives.get(0);
            if (first != null) {
                boolean allSame = true;
                for (IngredientSpec sp : step.inputs) {
                    if (sp.alternatives.isEmpty() || !sp.alternatives.get(0).matches(first)) {
                        allSame = false;
                        break;
                    }
                }
                if (allSame) return true;
            }
        }
        return false;
    }
}
