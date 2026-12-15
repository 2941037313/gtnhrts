package com.gtnhrts.production.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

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

    public RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                          RecipeStep recipe, WorldStation station, int batches,
                          boolean catalyst, boolean missing, String statusNote,
                          List<RecipeTreeNode> children) {
        this(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches, catalyst, missing,
                statusNote, children, false, 0);
    }

    private RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                           RecipeStep recipe, WorldStation station, int batches, boolean catalyst, boolean missing,
                           String statusNote, List<RecipeTreeNode> children, boolean unverified, int fromEarlierStages) {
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
        this.children = children == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(children));
        this.hasUnverifiedBranch = unverified || (missing && !this.children.isEmpty() && this.children.stream().anyMatch(c -> c != null && c.hasUnverifiedBranch));
        boolean materialGap = missing && recipe == null && !catalyst && !hasUnverifiedBranch
                && !PlanDiagnostics.unavailablePinReason().equals(this.statusNote);
        this.gatherableShortage = materialGap && RawMaterials.canGather(item);
        this.untracedShortage = materialGap && !gatherableShortage && RawMaterials.isUntracedIntermediate(item);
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

    static RecipeTreeNode unverifiedLeaf(ItemKey item, int count, int have, boolean catalyst) {
        return new RecipeTreeNode(item, count, have, 0, null, null, 0, catalyst, true,
                com.gtnhrts.client.RtsI18n.zhEn("这个分支尚未核实，可单独查看配方",
                        "Branch not fully checked; inspect its recipe"), Collections.emptyList(), true, 0);
    }

    RecipeTreeNode unverifiedRoute() {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                catalyst, true, statusNote, children, true, fromEarlierStages);
    }

    static RecipeTreeNode allocated(ItemKey item, int required, int earlier, boolean tool) {
        if (earlier == 0) return fromStock(item, required, tool);
        String note = tool
                ? com.gtnhrts.client.RtsI18n.zhEn("复用已预留的工具或模具", "Reuse reserved tool or mold")
                : com.gtnhrts.client.RtsI18n.zhEn("使用前序批次的余料或副产物", "Use surplus or byproducts from earlier batches");
        return new RecipeTreeNode(item, required, required - earlier, 0, null, null, 0, tool, false,
                note, Collections.emptyList(), false, earlier);
    }

    RecipeTreeNode withAllocatedInputs(int required, int allocated, int earlier) {
        String note = statusNote;
        if (missing && recipe == null && !hasUnverifiedBranch && !PlanDiagnostics.unavailablePinReason().equals(note)) {
            note = com.gtnhrts.client.RtsI18n.zhEnf("需要 %d，已有 %d，前序提供 %d，还缺 %d",
                    "Need %d, in stock %d, from earlier batches %d, short %d",
                    required, allocated - earlier, earlier, required - allocated);
        }
        return new RecipeTreeNode(item, required, allocated - earlier, craftedCount, recipe, station, batches,
                catalyst, missing, note, children, hasUnverifiedBranch, earlier);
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
