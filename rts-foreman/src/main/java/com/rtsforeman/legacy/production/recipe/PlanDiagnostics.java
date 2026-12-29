package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.client.RtsI18n;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PlanDiagnostics {
    private PlanDiagnostics() {}

    static ProductionPlan failure(ItemKey target, int count, int needed, boolean produceAdditional,
                                  Map<ItemKey, Integer> initialCopy, RecipeTreeNode diagTree) {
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
        // 回溯搜索尝试过的其他路线不能充当当前树的缺口。已展开但未能复算的整单只标为待核实。
        if (diagTree != null && !diagTree.missing) diagTree = diagTree.unverifiedRoute();
        List<ProductionPlan.MissingRequirement> missing = collectLeafMissingRequirements(diagTree);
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

    /** 同一种中间件可分批采用不同配方。仅将整棵树一致的选择提升为物品级提示。 */
    static void collectDiagnosticGuidedPins(RecipeTreeNode node, Map<String, String> outPins) {
        if (node == null || outPins == null) return;
        Map<String, String> choices = new LinkedHashMap<>();
        Set<String> mixed = new HashSet<>();
        collectChoices(node, outPins, choices, mixed);
        choices.keySet().removeAll(mixed);
        outPins.putAll(choices);
    }

    private static void collectChoices(RecipeTreeNode node, Map<String, String> manual,
                                       Map<String, String> choices, Set<String> mixed) {
        if (node == null || node.item == null) return;
        if (node.recipe == null) {
            for (RecipeTreeNode child : node.children) collectChoices(child,manual,choices,mixed);
            return;
        }
        String key = node.item.canonicalKey();
        if (!mixed.contains(key) && ProductionQueue.lookupPinnedValue(manual, node.item) == null) {
            String choice = guidedChoice(node);
            String previous = choices.putIfAbsent(key, choice);
            if (previous != null && !previous.equals(choice)) mixed.add(key);
        }
        for (RecipeTreeNode child : node.children) collectChoices(child, manual, choices, mixed);
    }

    /** 补料验证只开放树中实际选择的工序，避免重算时绕去一条完全不同的路线。 */
    static Replay replaySource(RecipeTreeNode tree) {
        return new Replay(tree);
    }

    /** 同一物品可以分批使用不同工序。保留每批选择，复算时先试预览中相同用量的配方。 */
    static final class Replay implements IRecipeSource {
        private final Map<ItemKey, List<RecipeStep>> choices;
        private final Map<ItemKey, List<Batch>> batches;
        private static final class Batch {
            final int needed;
            final int runs;
            final RecipeStep step;

            Batch(RecipeTreeNode node, RecipeStep step) {
                this.needed = node.requiredCount - node.fromStockCount - node.fromEarlierStages;
                this.runs = node.batches;
                this.step = step;
            }
        }
        private final Map<ItemKey, Set<RecipeStep>> originals;
        private final Map<String,List<RecipeTreeNode>> toolPlans = new LinkedHashMap<>();

        RecipeTreeNode toolFor(RecipeStep r, int slot, long completed) {
            var list = toolPlans.get(r.successfulRouteSignature() + "/" + slot);
            if (list == null) return null;
            for (RecipeTreeNode n : list) {
                if (completed < n.batches) return n.children.get(slot);
                completed -= n.batches;
            }
            return null;
        }

        private final Map<RecipeStep, List<IngredientSpec>> inputOrder = new IdentityHashMap<>();

        Replay(RecipeTreeNode tree) {
            choices = new LinkedHashMap<>();
            batches = new LinkedHashMap<>();
            originals = new LinkedHashMap<>();
            collect(tree);
        }

        private void collect(RecipeTreeNode node) {
            if (node.recipe == null) {
                for (RecipeTreeNode child : node.children) collect(child);
                return;
            }
            for (int i=0; i<node.children.size(); i++) if (node.children.get(i).tool != null)
                toolPlans.computeIfAbsent(node.recipe.successfulRouteSignature()+"/"+i, k -> new ArrayList<>()).add(node);
            originals.computeIfAbsent(node.item, ignored -> new HashSet<>()).add(node.recipe);
            RecipeStep selected = PinnedRecipeSpec.narrowStepToPinnedInputs(node.recipe, guidedChoice(node));
            List<RecipeStep> steps = choices.computeIfAbsent(node.item, ignored -> new ArrayList<>());
            if (!steps.contains(selected)) steps.add(selected);
            if (selected != node.recipe) {
                // 固定矿辞选项会改变候选数量。仍按预览时的槽位顺序扣料，保留工作台格子坐标。
                List<Integer> slots = new ArrayList<>();
                for (int i = 0; i < node.recipe.inputs.size(); i++) slots.add(i);
                slots.sort(Comparator.comparingInt(i -> node.recipe.inputs.get(i).allocationPriority()));
                List<IngredientSpec> order = new ArrayList<>(slots.size());
                for (int slot : slots) order.add(selected.inputs.get(slot));
                inputOrder.put(selected, order);
            }
            batches.computeIfAbsent(node.item, ignored -> new ArrayList<>()).add(new Batch(node, selected));
            for (RecipeTreeNode child : node.children) collect(child);
        }

        /** 通配木板和精确木板的枚举编号不同。按配方内容复核，防止沿用已经删除或修改过的工序。 */
        boolean stillAvailable(IRecipeSource source) {
            for (Map.Entry<ItemKey, Set<RecipeStep>> entry : originals.entrySet()) {
                List<RecipeStep> current = source.enabledProductionRecipes(entry.getKey());
                if (current == null) return false;
                for (RecipeStep old : entry.getValue()) {
                    if (current.contains(old)) continue;
                    String signature = old.successfulRouteSignature();
                    if (current.stream().noneMatch(step -> signature.equals(step.successfulRouteSignature()))) return false;
                }
            }
            return true;
        }

        List<IngredientSpec> allocationOrder(RecipeStep recipe) {
            List<IngredientSpec> ordered = inputOrder.get(recipe);
            return ordered == null ? IngredientSpec.allocationOrder(recipe.inputs) : ordered;
        }

        RecipeStep preferred(ItemKey key, int count, long completed) {
            RecipeStep matching = null;
            for (Batch batch : batches.getOrDefault(key, Collections.emptyList())) {
                if (batch.needed == count) {
                    if (completed == 0) return batch.step;
                    if (matching == null) matching = batch.step;
                }
                completed -= batch.runs;
            }
            return matching;
        }

        @Override
        public List<RecipeStep> findRecipesProducing(ItemKey key) {
            return choices.getOrDefault(key, Collections.emptyList());
        }
    }

    private static String guidedChoice(RecipeTreeNode node) {
        List<PinnedRecipeSpec.SlotInput> selected = new ArrayList<>();
        int childIndex = 0;
        for (IngredientSpec spec : IngredientSpec.allocationOrder(node.recipe.inputs)) {
            if (spec.isProgrammedCircuit || (!spec.nonConsumed && spec.count == 0)) continue;
            if (childIndex >= node.children.size()) return PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            RecipeTreeNode child = node.children.get(childIndex++);
            if (spec.nonConsumed || spec.alternatives.size() <= 1) continue;
            // 多批次可能混用几种材料。树节点只显示一种，强制锁定它会排除已经分配的其他材料。
            if ((child.recipe==null && !child.children.isEmpty()) || (child.requiredCount > 1 && child.fromStockCount + child.fromEarlierStages > 0) || !spec.accepts(child.item)) {
                return PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            }
            selected.add(PinnedRecipeSpec.SlotInput.single(child.item, spec.count));
        }
        return selected.isEmpty() ? PinnedRecipeSpec.encodeIndexedChoice(node.recipe)
                : PinnedRecipeSpec.encodeWithFocusedInputs(node.recipe, selected);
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
            out.add(new ProductionPlan.MissingRequirement(acc.item, acc.missingCount, acc.reason, acc.stationMissing,
                    acc.machineId, acc.minTier));
        }
        return out;
    }

    private static final class LeafMissingAcc {
        final ItemKey item;
        int missingCount;
        final String reason;
        final boolean isCatalystOrStation;
        final boolean stationMissing;
        final String machineId;
        final int minTier;

        LeafMissingAcc(ItemKey item, int missingCount, String reason, boolean catalyst, boolean stationMissing,
                       String machineId, int minTier) {
            this.item = item;
            this.missingCount = missingCount;
            this.reason = reason;
            this.isCatalystOrStation = catalyst || stationMissing;
            this.stationMissing = stationMissing;
            this.machineId = machineId;
            this.minTier = Math.max(0, minTier);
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
                out.put(stKey, new LeafMissingAcc(node.item, shortfall, node.statusNote, false, true,
                        node.recipe == null ? null : node.recipe.machineId,
                        node.recipe == null ? 0 : node.recipe.minTier));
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

        if (node.recipe != null) return;
        int shortfall = node.catalyst ? 1 : Math.max(1, node.requiredCount - node.fromStockCount - node.fromEarlierStages);
        String key = (node.catalyst ? "cat:" : "mat:") + node.item.canonicalKey();
        LeafMissingAcc prev = out.get(key);
        if (prev == null) {
            String reason = node.statusNote != null && !node.statusNote.isEmpty()
                    ? node.statusNote
                    : RtsI18n.trf("gtnhrts.plan.missing_amt", "Missing %d", shortfall);
            out.put(key, new LeafMissingAcc(node.item, shortfall, reason, node.catalyst, false, null, 0));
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
        return mr.materialLabel();
    }

    static String unavailablePinReason() {
        return RtsI18n.zhEn("当前配方表找不到已固定的配方，请重新选择",
                "Pinned recipe unavailable in the current recipe list; choose another recipe");
    }
}
