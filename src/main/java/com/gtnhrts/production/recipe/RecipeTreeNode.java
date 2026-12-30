package com.gtnhrts.production.recipe;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 受 NEI-RecipeTree 的 MaterialNode 启发的分层生产配方树节点。
 * 与扁平执行阶段同步构建，使 RTS 界面能够直观展示完整的多阶段机器/合成树、
 * 用红色高亮标出缺失的底层叶节点原料，并支持点击任意节点直接跳转到 NEI 切换替代配方。
 */
public final class RecipeTreeNode {
    public final ItemKey item;
    public final int requiredCount;
    public final int fromStockCount;
    /** 假设缺料补齐后，由前序批次的余量、确定副产物或已预留工具满足的数量。 */
    public final int fromEarlierStages;
    public final int craftedCount;
    public final RecipeStep recipe;
    public final WorldStation station;
    public final int batches;
    public final boolean catalyst;
    public final boolean missing;
    public final boolean hasUnverifiedBranch;
    private final boolean gatherableShortage;
    private final boolean untracedShortage;
    public final String statusNote;
    public final List<RecipeTreeNode> children;

    // 只有按数量生成的缺料说明需要在跨分支汇总时重写。样板、指定做法等说明保留原文。
    enum Shortage { MATERIAL, STOCK_ONLY }
    private final Shortage shortage;

    public RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                          RecipeStep recipe, WorldStation station, int batches,
                          boolean catalyst, boolean missing, String statusNote,
                          List<RecipeTreeNode> children) {
        this(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches, catalyst, missing,
                statusNote, children, false, 0, null);
    }

    private RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                           RecipeStep recipe, WorldStation station, int batches, boolean catalyst, boolean missing,
                           String statusNote, List<RecipeTreeNode> children, boolean unverified, int fromEarlierStages,
                           Shortage shortage) {
        this.item = item;
        this.requiredCount = requiredCount;
        this.fromStockCount = fromStockCount;
        this.fromEarlierStages = fromEarlierStages;
        this.craftedCount = craftedCount;
        this.recipe = recipe;
        this.station = station;
        this.batches = batches;
        this.catalyst = catalyst;
        this.missing = missing;
        this.statusNote = statusNote == null ? "" : statusNote;
        this.shortage = shortage;
        this.children = children == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(children));
        this.hasUnverifiedBranch = unverified || (missing && !this.children.isEmpty() && this.children.stream().anyMatch(c -> c != null && c.hasUnverifiedBranch));
        boolean materialGap = missing && recipe == null && !catalyst && !hasUnverifiedBranch
                && !PlanDiagnostics.unavailablePinReason().equals(this.statusNote);
        this.gatherableShortage = materialGap && RawMaterials.canGather(item);
        this.untracedShortage = materialGap && !gatherableShortage && RawMaterials.isUntracedIntermediate(item);
    }

    static String productionNote(RecipeStep recipe, WorldStation station, int batches, boolean chunked) {
        return (station != null ? station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                + " x" + batches + (chunked ? " (" + RtsI18n.tr("gtnhrts.plan.chunked", "chunked") + ")" : "")
                + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
    }

    private record InputSlot(int index, ItemKey item) {}

    /** 按实际分波的输入汇总整棵子树。配方槽位相同但选了不同材料时，分别保留。 */
    static List<RecipeTreeNode> waveInputs(List<RecipeTreeNode> waves) {
        if (waves.isEmpty()) return Collections.emptyList();
        if (waves.size() == 1) return waves.get(0).children;
        Map<InputSlot, List<RecipeTreeNode>> slots = new LinkedHashMap<>();
        for (RecipeTreeNode wave : waves) {
            for (int i = 0; i < wave.children.size(); i++) {
                RecipeTreeNode input = wave.children.get(i);
                slots.computeIfAbsent(new InputSlot(i, input.item), k -> new ArrayList<>()).add(input);
            }
        }
        List<RecipeTreeNode> result = new ArrayList<>(slots.size());
        RecipeStep parent = waves.get(0).recipe;
        for (List<RecipeTreeNode> inputs : slots.values()) {
            // 同一件工具可能第一轮才做出来，以后各轮只需复用。
            if (inputs.stream().anyMatch(input -> input.catalyst)) {
                result.add(inputs.stream().filter(input -> input.recipe != null).findFirst().orElse(inputs.get(0)));
                continue;
            }
            // 有的波次直接用库存，有的需要补做。不同加工路线不能合成一条虚假的配方。
            Map<String, List<RecipeTreeNode>> routes = new LinkedHashMap<>();
            for (RecipeTreeNode input : inputs) {
                if (input.recipe != null) {
                    routes.computeIfAbsent(input.recipe.recipeId, k -> new ArrayList<>()).add(input);
                }
            }
            if (routes.size() <= 1) {
                result.add(combineInput(parent, inputs));
            } else {
                for (RecipeTreeNode input : inputs) {
                    if (input.recipe == null) routes.computeIfAbsent(null, k -> new ArrayList<>()).add(input);
                }
                for (List<RecipeTreeNode> route : routes.values()) result.add(combineInput(parent, route));
            }
        }
        return result;
    }

    private static RecipeTreeNode combineInput(RecipeStep parent, List<RecipeTreeNode> inputs) {
        if (inputs.size() == 1) return inputs.get(0);
        int required = 0, stock = 0, produced = 0, runs = 0, earlier = 0;
        RecipeTreeNode sample = inputs.get(0);
        List<RecipeTreeNode> made = new ArrayList<>();
        for (RecipeTreeNode input : inputs) {
            required = sum(required, input.requiredCount);
            stock = sum(stock, input.fromStockCount);
            produced = sum(produced, input.craftedCount);
            runs = sum(runs, input.batches);
            earlier = sum(earlier, input.fromEarlierStages);
            if (input.recipe != null) {
                made.add(input);
                if (sample.recipe == null || input.batches > sample.batches) sample = input;
            }
        }
        // 接水次数要累加，下一轮能拿回的空桶只需备齐单轮最大用量。
        boolean refill = false;
        if (sample.recipe != null && sample.recipe.kind == RecipeStep.Kind.WATER_FILL
                && sample.item.isFilledWaterBucket() && sample.children.size() == 1) {
            ItemKey empty = sample.children.get(0).item;
            refill = parent.extraOutputs.stream().anyMatch(ret -> ret.count > 0
                    && (ret.item.matches(empty)
                    || (RecipeSearch.isEmptyBucketKey(ret.item) && RecipeSearch.isEmptyBucketKey(empty))));
        }
        String note = sample.recipe == null ? sample.statusNote : productionNote(sample.recipe, sample.station, runs, made.size() > 1);
        return new RecipeTreeNode(sample.item, required, stock, produced, sample.recipe, sample.station, runs,
                false, false, note, refill ? sample.children : waveInputs(made), false, earlier, null);
    }

    private static int sum(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    public static RecipeTreeNode fromStock(ItemKey item, int count, boolean catalyst) {
        return new RecipeTreeNode(item, count, count, 0, null, null, 0, catalyst, false,
                catalyst
                        ? com.gtnhrts.client.RtsI18n.tr("gui.gtnhrts.tree.tool_ready", "Tool/Mold Ready")
                        : com.gtnhrts.client.RtsI18n.tr("gui.gtnhrts.tree.in_stock", "In Stock"),
                Collections.emptyList());
    }

    public static RecipeTreeNode missingLeaf(ItemKey item, int required, int had, boolean catalyst, String reason) {
        return new RecipeTreeNode(item, required, had, 0, null, null, 0, catalyst, true,
                reason, Collections.emptyList());
    }

    static RecipeTreeNode materialShortage(ItemKey item, int required, int had, boolean catalyst, Shortage shortage) {
        String note = shortage == Shortage.STOCK_ONLY
                ? RtsI18n.zhEn("只用库存，缺少 ", "Stock only, short by ") + Math.max(0, required - had) + unit(item)
                : RtsI18n.trf("gtnhrts.plan.need_have", "Need %d (have %d)", required, had);
        return new RecipeTreeNode(item, required, had, 0, null, null, 0, catalyst, true,
                note, List.of(), false, 0, shortage);
    }

    private static String unit(ItemKey item) {
        return item.isFluid() ? " L" : item.isSmelteryFluid() ? " mB" : "";
    }

    String combinedShortageNote(int total) {
        if (shortage == null && !statusNote.isEmpty()) return statusNote;
        String prefix = shortage == Shortage.STOCK_ONLY
                ? RtsI18n.zhEn("只用库存，共缺 ", "Stock only, total shortfall ")
                : RtsI18n.zhEn("共缺 ", "Total shortfall ");
        return prefix + total + unit(item);
    }

    static RecipeTreeNode unverifiedLeaf(ItemKey item, int count, int have, boolean catalyst) {
        return new RecipeTreeNode(item, count, have, 0, null, null, 0, catalyst, true,
                com.gtnhrts.client.RtsI18n.zhEn("这个分支尚未核实，可单独查看做法",
                        "Branch not fully checked. Review its method separately."), Collections.emptyList(), true, 0, null);
    }

    RecipeTreeNode unverifiedRoute() {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                catalyst, true, statusNote, children, true, fromEarlierStages, shortage);
    }

    static RecipeTreeNode wornTool(ItemKey item, int uses) {
        String note = uses > 0 ? RtsI18n.zhEnf("还可用 %d 次，用完后再核对备用工具", "%d uses left, check spares when exhausted", uses)
                : RtsI18n.zhEn("前面的工序可能用尽工具，开工前会再检查", "Earlier steps may use up this tool. Recheck before crafting.");
        return new RecipeTreeNode(item, 1, uses > 0 ? 1 : 0, 0, null, null, 0, true, false, note, List.of());
    }

    RecipeTreeNode asTool() {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                true, missing, statusNote, children, hasUnverifiedBranch, fromEarlierStages, shortage);
    }

    static RecipeTreeNode allocated(ItemKey item, int required, int earlier, boolean tool) {
        if (earlier == 0) return fromStock(item, required, tool);
        String note = tool
                ? com.gtnhrts.client.RtsI18n.zhEn("复用已预留的工具或模具", "Reuse reserved tool or mold")
                : com.gtnhrts.client.RtsI18n.zhEn("使用前序批次的余料或副产物", "Use surplus or byproducts from earlier batches");
        return new RecipeTreeNode(item, required, required - earlier, 0, null, null, 0, tool, false,
                note, Collections.emptyList(), false, earlier, null);
    }

    RecipeTreeNode withAllocatedInputs(int required, int allocated, int earlier) {
        String note = statusNote;
        Shortage kind = shortage;
        if (missing && recipe == null && !hasUnverifiedBranch && !PlanDiagnostics.unavailablePinReason().equals(note)) {
            if (kind == null) kind = Shortage.MATERIAL;
            note = RtsI18n.zhEnf("需要 %d，已有 %d，前序提供 %d，还缺 %d",
                    "Need %d, in stock %d, from earlier batches %d, short %d",
                    required, allocated - earlier, earlier, required - allocated) + unit(item);
            if (kind == Shortage.STOCK_ONLY) note = RtsI18n.zhEn("只用库存，", "Stock only. ") + note;
        }
        return new RecipeTreeNode(item, required, allocated - earlier, craftedCount, recipe, station, batches,
                catalyst, missing, note, children, hasUnverifiedBranch, earlier, kind);
    }

    /** 只标注尚需补充的末端材料，现货、复用工具和未核实分支保留各自的状态。 */
    public boolean isGatherableShortage() {
        return gatherableShortage;
    }

    public boolean isUntracedShortage() {
        return untracedShortage;
    }

    public boolean isStationMissing() {
        return recipe != null && station == null && recipe.kind != RecipeStep.Kind.CRAFTING_2X2
                && recipe.kind != RecipeStep.Kind.CHISEL;
    }

    RecipeTreeNode withDelivered(int count) {
        if (count == 0) return this;
        return new RecipeTreeNode(item, requiredCount + count, fromStockCount + count, craftedCount, recipe,
                station, batches, catalyst, missing, statusNote, children, hasUnverifiedBranch, fromEarlierStages, shortage);
    }

    private static final String KIT = "gtnhrts:multiblock_kit";

    public boolean isKitRoot() { return item != null && KIT.equals(item.registryId); }

    static RecipeTreeNode kit(ItemKey controller, int sets, List<RecipeTreeNode> children) {
        String label = RtsI18n.zhEn("多方块套装", "Multiblock kit");
        var icon = new ItemKey(KIT, controller.meta, controller.displayName + " · " + label, java.util.Set.of());
        boolean missing = children.stream().anyMatch(child -> child.missing);
        return new RecipeTreeNode(icon, sets, 0, 0, null, null, 0, false, missing, label, children);
    }

    public boolean isLeaf() {
        return children.isEmpty();
    }

    public boolean isMachineNode() {
        return recipe != null && recipe.isMachineRecipe();
    }

    public boolean isCraftingFallback() {
        return recipe != null && recipe.isCraftingRecipe();
    }
}
