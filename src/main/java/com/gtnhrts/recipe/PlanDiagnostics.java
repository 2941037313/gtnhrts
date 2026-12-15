package com.gtnhrts.recipe;

import com.gtnhrts.client.RtsI18n;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PlanDiagnostics {
    private PlanDiagnostics() {}

    static ProductionPlan failure(ItemKey target, int count, int needed, boolean produceAdditional,
                                  Map<ItemKey, Integer> initialCopy, RecipeTreeNode diagTree,
                                  ProductionPlan.MissingRequirement deepestFailure,
                                  List<ProductionPlan.MissingRequirement> bestMissing) {
        if (diagTree != null && unavailablePinReason().equals(diagTree.statusNote)) {
            return ProductionPlan.fail(target, count, initialCopy, Collections.emptyList(), diagTree,
                    target.displayName + " · " + diagTree.statusNote);
        }
        if (produceAdditional && diagTree != null && diagTree.missing && diagTree.recipe == null
                && diagTree.isLeaf() && diagTree.fromStockCount >= needed) {
            String reason = RtsI18n.zhEnf("未找到匹配的制造配方，库存已有 %d", "No matching production recipe; %d in stock",
                    diagTree.fromStockCount);
            RecipeTreeNode root = RecipeTreeNode.missingLeaf(target, needed, diagTree.fromStockCount, false, reason);
            return ProductionPlan.fail(target, count, initialCopy, Collections.emptyList(), root,
                    RtsI18n.zhEnf("无法增产 %d × %s（%s）", "Cannot produce %d additional %s (%s)", count, target.displayName, reason));
        }
        List<ProductionPlan.MissingRequirement> leafMissing = collectLeafMissingRequirements(diagTree);
        List<ProductionPlan.MissingRequirement> missing;
        if (!leafMissing.isEmpty() || (diagTree != null && diagTree.hasUnverifiedBranch)) {
            missing = leafMissing;
        } else {
            // 仅保留确实出现在当前诊断树中的缺料记录，防止无关回溯死分支的残留失败项污染顶部提示
            missing = filterMissingAgainstDiagnosticTree(diagTree, deepestFailure, bestMissing, target, needed);
        }
        if (missing.isEmpty()) {
            return ProductionPlan.fail(target, count, initialCopy, missing, diagTree,
                    RtsI18n.zhEnf("%s 的配方链尚未核实，展开诊断查看中间件。", "Unverified recipe chain for %s; inspect its components.", target.displayName));
        }
        StringBuilder sb = new StringBuilder(RtsI18n.trf("gtnhrts.plan.cannot_produce_final",
                "Cannot produce %dx %s — Shortfall for this route:", count, target.displayName)).append(' ');
        for (int i = 0; i < Math.min(5, missing.size()); i++) {
            if (i > 0) sb.append(", ");
            ProductionPlan.MissingRequirement mr = missing.get(i);
            sb.append(formatConciseMissingItem(mr));
        }
        if (missing.size() > 5) {
            sb.append(" (+").append(missing.size() - 5).append(")");
        }
        return ProductionPlan.fail(target, count, initialCopy, missing, diagTree, sb.toString());
    }

    /** 收集诊断树选中的配方，在精确求解时再次验证这条路线。 */
    static void collectDiagnosticGuidedPins(RecipeTreeNode node, Map<String, String> outPins) {
        if (node == null || outPins == null) return;
        if (node.item != null && node.recipe != null && ProductionQueue.lookupPinnedValue(outPins, node.item) == null) {
            outPins.put(node.item.canonicalKey(), guidedChoice(node));
        }
        if (node.children != null) {
            for (RecipeTreeNode ch : node.children) {
                collectDiagnosticGuidedPins(ch, outPins);
            }
        }
    }

    /** 补料验证只开放树中实际选择的工序，避免重算时绕去一条完全不同的路线。 */
    static IRecipeSource replaySource(RecipeTreeNode tree) {
        Map<ItemKey, List<RecipeStep>> choices = new LinkedHashMap<>();
        collectSteps(tree, choices);
        return key -> choices.getOrDefault(key, Collections.emptyList());
    }

    private static void collectSteps(RecipeTreeNode node, Map<ItemKey, List<RecipeStep>> choices) {
        if (node.recipe == null) return;
        List<RecipeStep> steps = choices.computeIfAbsent(node.item, ignored -> new ArrayList<>());
        if (!steps.contains(node.recipe)) steps.add(node.recipe);
        for (RecipeTreeNode child : node.children) collectSteps(child, choices);
    }

    private static String guidedChoice(RecipeTreeNode node) {
        List<PinnedRecipeSpec.SlotInput> selected = new ArrayList<>();
        int childIndex = 0;
        for (IngredientSpec spec : IngredientSpec.allocationOrder(node.recipe.inputs)) {
            if (spec.isProgrammedCircuit || (!spec.nonConsumed && spec.count == 0)) continue;
            if (childIndex >= node.children.size()) return PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            RecipeTreeNode child = node.children.get(childIndex++);
            if (spec.alternatives.size() <= 1) continue;
            // 多批次可能混用几种材料。树节点只显示一种，强制锁定它会排除已经分配的其他材料。
            if ((child.requiredCount > 1 && child.fromStockCount + child.fromEarlierStages > 0) || !spec.accepts(child.item)) {
                return PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            }
            selected.add(PinnedRecipeSpec.SlotInput.single(child.item, spec.count));
        }
        return selected.isEmpty() ? PinnedRecipeSpec.encodeIndexedChoice(node.recipe)
                : PinnedRecipeSpec.encodeWithFocusedInputs(node.recipe, selected);
    }

    /** 递归收集诊断树中实际出现过的所有物品规范键集合，用于过滤无关回溯分支的残留失败记录。 */
    private static void collectTreeCanonicalKeys(RecipeTreeNode node, Set<String> outKeys) {
        if (node == null || outKeys == null) return;
        if (node.item != null) {
            outKeys.add(node.item.canonicalKey());
        }
        if (node.children != null) {
            for (RecipeTreeNode ch : node.children) {
                collectTreeCanonicalKeys(ch, outKeys);
            }
        }
    }

    /**
     * 当诊断树未能提取出叶节点缺口时，严格过滤回溯残留的 {@code bestMissing}，
     * 只显示当前路线实际需要的材料。
     */
    private static List<ProductionPlan.MissingRequirement> filterMissingAgainstDiagnosticTree(
            RecipeTreeNode diagTree, ProductionPlan.MissingRequirement deepestFailure,
            List<ProductionPlan.MissingRequirement> bestMissing, ItemKey target, int needed) {
        Set<String> treeItems = new HashSet<>();
        collectTreeCanonicalKeys(diagTree, treeItems);
        List<ProductionPlan.MissingRequirement> filtered = new ArrayList<>();
        if (deepestFailure != null && deepestFailure.item != null
                && treeItems.contains(deepestFailure.item.canonicalKey())) {
            filtered.add(deepestFailure);
        }
        for (ProductionPlan.MissingRequirement mr : bestMissing) {
            if (mr != null && mr.item != null
                    && treeItems.contains(mr.item.canonicalKey())
                    && !filtered.contains(mr)) {
                filtered.add(mr);
            }
        }
        if (diagTree != null && diagTree.recipe != null) {
            filtered.removeIf(gap -> target.equals(gap.item));
            return filtered;
        }
        if (!filtered.isEmpty()) {
            return filtered;
        }
        return Collections.singletonList(new ProductionPlan.MissingRequirement(
                target, needed,
                RtsI18n.tr("gtnhrts.plan.no_recipe_or_station",
                        "No satisfiable recipe or missing base resources/stations")));
    }

    /**
     * 从诊断 {@link RecipeTreeNode} 中收集并汇总真正的叶节点瓶颈（缺失的基础材料、无法合成的工具/催化剂
     * 以及缺失的必需机器），跨所有分支累加相同基础材料的总缺口，避免板材/导线等中间产物掩盖真正缺失的金属锭。
     */
    static List<ProductionPlan.MissingRequirement> collectLeafMissingRequirements(RecipeTreeNode root) {
        if (root == null || !root.missing) {
            return Collections.emptyList();
        }
        Map<String, LeafMissingAcc> aggregated = new LinkedHashMap<>();
        collectLeafMissingRecursive(root, aggregated);
        if (aggregated.isEmpty()) {
            return Collections.emptyList();
        }
        List<ProductionPlan.MissingRequirement> out = new ArrayList<>(aggregated.size());
        for (LeafMissingAcc acc : aggregated.values()) {
            out.add(new ProductionPlan.MissingRequirement(acc.item, acc.missingCount, acc.reason, acc.stationMissing));
        }
        return out;
    }

    private static final class LeafMissingAcc {
        final ItemKey item;
        int missingCount;
        final String reason;
        final boolean isCatalystOrStation;
        final boolean stationMissing;

        LeafMissingAcc(ItemKey item, int missingCount, String reason, boolean catalyst, boolean stationMissing) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
            this.isCatalystOrStation = catalyst || stationMissing;
            this.stationMissing = stationMissing;
        }
    }

    private static void collectLeafMissingRecursive(RecipeTreeNode node, Map<String, LeafMissingAcc> out) {
        if (node == null || !node.missing || node.item == null || (node.isLeaf() && node.hasUnverifiedBranch)) return;
        boolean nodeStationMissing = node.isStationMissing();
        boolean anyMissingChild = false;
        for (RecipeTreeNode ch : node.children) {
            if (ch != null && ch.missing) {
                anyMissingChild = true;
                break;
            }
        }

        if (nodeStationMissing) {
            String stKey = "station:" + node.item.canonicalKey() + ":" + node.statusNote;
            if (!out.containsKey(stKey)) {
                int shortfall = Math.max(1, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
                out.put(stKey, new LeafMissingAcc(node.item, shortfall, node.statusNote, false, true));
            }
            if (anyMissingChild) {
                for (RecipeTreeNode ch : node.children) {
                    collectLeafMissingRecursive(ch, out);
                }
            }
            return;
        }

        if (anyMissingChild) {
            for (RecipeTreeNode ch : node.children) {
                collectLeafMissingRecursive(ch, out);
            }
            return;
        }

        int shortfall = node.catalyst ? 1 : Math.max(1, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
        String key = (node.catalyst ? "cat:" : "mat:") + node.item.canonicalKey();
        LeafMissingAcc prev = out.get(key);
        if (prev == null) {
            String reason = node.statusNote != null && !node.statusNote.isEmpty()
                    ? node.statusNote
                    : RtsI18n.trf("gtnhrts.plan.missing_amt", "Missing %d", shortfall);
            out.put(key, new LeafMissingAcc(node.item, shortfall, reason, node.catalyst, false));
        } else if (!prev.isCatalystOrStation) {
            prev.missingCount = (int) Math.min(Integer.MAX_VALUE, (long) prev.missingCount + shortfall);
        }
    }

    private static String formatConciseMissingItem(ProductionPlan.MissingRequirement mr) {
        if (mr == null || mr.item == null) return "";
        String r = mr.reason != null ? mr.reason : "";
        if (mr.stationMissing || r.equals(unavailablePinReason())) {
            return mr.item.displayName + " (" + r + ")";
        }
        if (mr.item.isFluid() || mr.item.isSmelteryFluid()) return mr.item.displayName + " " + mr.missingCount + " mB";
        return mr.item.displayName + " ×" + Math.max(1, mr.missingCount);
    }

    static String unavailablePinReason() {
        return RtsI18n.zhEn("当前配方表找不到已固定的配方，请重新选择",
                "Pinned recipe unavailable in the current recipe list; choose another recipe");
    }
}
