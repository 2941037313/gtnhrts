package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

import com.gtnhrts.production.recipe.RecipeSelection.CandidateOption;

/**
 * 比较同一订单的完整路线。局部看起来最便宜的工序，可能用掉另一道工序唯一能用的材料。
 * 每次只保存已经选过的分叉，换一条路线时从原库存重新分配，后续分叉重新计算。
 */
final class ShortageRoutes {
    private static final int MAX_TRIALS = 48;
    static final int MAX_CHOICES = 12;

    private static final class Trial {
        final int[] prefix;
        final int priority;
        final int serial;

        Trial(int[] prefix, int priority, int serial) {
            this.prefix = prefix;
            this.priority = priority;
            this.serial = serial;
        }
    }

    private final NavigableSet<Trial> pending = new TreeSet<>(Comparator
            .comparingInt((Trial trial) -> trial.priority).thenComparingInt(trial -> trial.serial));
    private Trial current;
    private int serial;
    private int backwardSteps;
    private int primitiveFurnaces;
    private boolean unstockedRemelt;
    private int cursor;
    private int trials;
    private final List<Cost> routes = new ArrayList<>();
    private RecipeTreeNode ready;
    private RecipeSelection.OrderCost readyCost;
    private Set<ItemKey> readyInputs;

    private final ReachabilityMap materials;

    ShortageRoutes(ReachabilityMap materials) {
        this.materials = materials;
        pending.add(new Trial(new int[0], 0, serial++));
    }

    boolean next() {
        if (trials >= MAX_TRIALS || pending.isEmpty()) return false;
        current = pending.pollFirst();
        backwardSteps = 0;
        primitiveFurnaces = 0;
        unstockedRemelt = false;
        trials++;
        cursor = 0;
        return true;
    }

    /** 先覆盖不同位置的首选替代方案，避免靠前的某个矿辞占满整笔订单的试算次数。 */
    int choose(int count) {
        if (count <= 1) return 0;
        int position = cursor++;
        if (position < current.prefix.length) {
            int choice = current.prefix[position];
            return choice < count ? choice : 0;
        }
        int room = MAX_TRIALS - trials;
        for (int choice = 1; choice < Math.min(MAX_CHOICES, count) && room > 0; choice++) {
            int priority = current.priority + choice;
            if (pending.size() == room && pending.last().priority <= priority) break;
            int[] alternative = Arrays.copyOf(current.prefix, position + 1);
            alternative[position] = choice;
            pending.add(new Trial(alternative, priority, serial++));
            if (pending.size() > room) pending.pollLast();
        }
        return 0;
    }

    boolean hasCompleteRoute() {
        return ready != null;
    }

    boolean hasPreferredAlternative() {
        return !pending.isEmpty() && pending.first().priority == 0;
    }

    void recordBackwardStep() {
        backwardSteps++;
    }

    /** 前一批可能用尽了钢粉或氧气。当前批缺料时，先试另一种炉，保留此前的工序选择。 */
    RecipeTreeNode chooseRecipe(List<CandidateOption> options, Function<CandidateOption, RecipeTreeNode> expand) {
        int position = cursor;
        CandidateOption selected = options.get(choose(options.size()));
        if (selected.primitiveFallback) primitiveFurnaces++;
        if (selected.needsFluidPreparation) recordBackwardStep();
        unstockedRemelt |= selected.unstockedRemelt;
        RecipeTreeNode node = expand.apply(selected);
        // 每个分支都缺料时，避免因一件气体单元看似便宜，倒推液氧、硅烷或裂化副产物。
        if (node.missing && !selected.directFluidFeed && !selected.readyFromStock
                && options.stream().anyMatch(o -> o.directFluidFeed && o.station != null)) {
            recordBackwardStep();
        }
        if (!node.missing || position < current.prefix.length || trials >= MAX_TRIALS
                || !"gt.recipe.blastfurnace".equals(selected.recipe.machineId)) return node;
        for (int i = 1; i < options.size(); i++) {
            if (!options.get(i).primitiveFallback) continue;
            int[] fallback = Arrays.copyOf(current.prefix, position + 1);
            fallback[position] = i;
            pending.removeIf(trial -> Arrays.equals(trial.prefix, fallback));
            pending.add(new Trial(fallback, 0, serial++));
            if (pending.size() > MAX_TRIALS - trials) pending.pollLast();
            break;
        }
        return node;
    }

    /** 单步普通现货不再展开。多步路线在原有预算内继续比较，避免预览先把绕路钉死。 */
    boolean consider(RecipeTreeNode tree, ShortageInventory inventory) {
        Cost cost = new Cost(tree, inventory.stockCost(), backwardSteps, primitiveFurnaces, unstockedRemelt, materials);
        if (tree.missing) {
            routes.add(cost);
            return false;
        }
        // 已有完整试算时按执行规划的准则比较，不能为省一件原料绕开现成的组件。
        var complete = new RecipeSelection.OrderCost(cost.materials, cost.work, primitiveFurnaces > 0
                || backwardSteps > 0 || unstockedRemelt || cost.chanceSteps > 0);
        if (ready == null || complete.improvesRoute(readyCost, inventory.stockInputs(), readyInputs)) {
            ready = tree;
            readyCost = complete;
            readyInputs = inventory.stockInputs();
        }
        return !cost.work.usesSmeltery && !cost.work.usesSingleUse && cost.work.steps == 1;
    }

    /** 缺料树生成后只验证排名靠前的几条，不能让大量变体拖住预览。 */
    RecipeTreeNode best(Predicate<RecipeTreeNode> canReproduce) {
        if (ready != null) return ready;
        routes.sort(Cost.ORDER);
        Cost first = routes.get(0);
        if (first.tree.recipe == null || first.unverified > 0
                || first.unavailablePin || !first.missingStations.isEmpty()) return first.tree;
        int checked = 0;
        for (Cost candidate : routes) {
            if (candidate.unverified > 0 || candidate.unavailablePin || checked >= 4) break;
            if (!candidate.missingStations.isEmpty()) continue;
            checked++;
            if (canReproduce.test(candidate.tree)) return candidate.tree;
        }
        return first.tree.unverifiedRoute();
    }

    private static final class Cost {
        // 看完一条路线后才比较实际缺口。数值相同则保留原有的任务提示和材质偏好顺序。
        static final Comparator<Cost> ORDER = Comparator
                .comparingInt((Cost cost) -> cost.unverified)
                .thenComparing(cost -> cost.unavailablePin)
                // 比较整条路线时也保留缺料诊断的回熔降级。现货和手选路线不受影响。
                .thenComparing(cost -> cost.unstockedRemelt)
                .thenComparing(cost -> cost.unknownOrigin)
                .thenComparingInt(cost -> cost.missingStations.size())
                .thenComparingInt(cost -> cost.missingTier)
                .thenComparingInt(cost -> cost.untracedInputs)
                .thenComparing(cost -> cost.work.usesSingleUse)
                .thenComparing(cost -> cost.work.usesSmeltery)
                .thenComparingInt(cost -> cost.primitiveFurnaces)
                .thenComparingInt(cost -> cost.backwardSteps)
                .thenComparingInt(cost -> cost.uncommonInputs)
                .thenComparingInt(cost -> cost.chanceSteps)
                .thenComparingDouble(cost -> cost.missingUnits)
                .thenComparingInt(cost -> cost.missingKinds)
                .thenComparingDouble(cost -> cost.materials)
                .thenComparingInt(cost -> cost.work.washes)
                .thenComparingInt(cost -> cost.work.changes)
                .thenComparingInt(cost -> cost.work.steps)
                .thenComparingDouble(cost -> cost.perOutput)
                .thenComparingLong(cost -> cost.work.ticks);

        final RecipeTreeNode tree;
        final Set<String> missingStations = new HashSet<>();
        final int backwardSteps;
        final int primitiveFurnaces;
        int unverified;
        boolean unavailablePin;
        final boolean unstockedRemelt;
        boolean unknownOrigin;
        int missingTier;
        int untracedInputs;
        final RecipeSelection.RouteWork work = new RecipeSelection.RouteWork();
        int uncommonInputs;
        int chanceSteps;
        double missingUnits;
        int missingKinds;
        double materials;
        double perOutput;


        Cost(RecipeTreeNode tree, double stockCost, int backwardSteps, int primitiveFurnaces,
             boolean unstockedRemelt, ReachabilityMap sources) {
            this.unstockedRemelt = unstockedRemelt;
            this.backwardSteps = backwardSteps;
            this.primitiveFurnaces = primitiveFurnaces;
            this.tree = tree;
            materials = stockCost;
            for (ProductionPlan.MissingRequirement gap : PlanDiagnostics.collectLeafMissingRequirements(tree)) {
                if (gap.stationMissing) continue;
                if (gap.unavailablePin()) {
                    // 已失效的钉选无法通过补一件中间件解决，也不能占用其他路线的复算名额。
                    unavailablePin = true;
                    continue;
                }
                // 无矿辞的跨模组零件也可能没有来源。补一件成品不能算作比多采两块矿更便宜。
                boolean unknown = sources != null && !sources.isReachable(gap.item);
                if (RawMaterials.canGather(gap.item)) {
                    if (unknown) uncommonInputs++;
                } else if (!FluidSupply.isSteam(gap.item)) {
                    // 锅炉供汽有明确来源，即使储罐暂时为空，也不能因此改选缺少石化原料的路线。
                    boolean untraced = RawMaterials.isUntracedIntermediate(gap.item);
                    // 还有少量库存时，可达图也会标记为可达。缺口没有上游来源的流体
                    // 不应压过能用已有原料加工、只缺机器的路线。
                    if (unknown || (untraced && gap.item.isFluid())) unknownOrigin = true;
                    if (unknown || untraced) untracedInputs++;
                }
                missingUnits += RecipeStep.materialUnits(gap.item, gap.missingCount);
                missingKinds++;
            }
            accumulate(tree);
        }

        private void accumulate(RecipeTreeNode node) {
            if (node.isLeaf() && node.hasUnverifiedBranch) unverified++;
            RecipeStep step = node.recipe;
            if (step == null) return;
            if (node.isStationMissing()) {
                missingStations.add(step.machineId);
                missingTier = Math.max(missingTier, step.minTier);
            }
            if (step.outputChance < 10000) chanceSteps++;
            perOutput += step.consumedInputsPerOutput();
            for (RecipeTreeNode child : node.children) accumulate(child);
            work.add(step, node.station, node.batches);
        }
    }
}
