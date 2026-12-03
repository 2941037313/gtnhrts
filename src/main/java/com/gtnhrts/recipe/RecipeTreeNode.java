package com.gtnhrts.recipe;

import com.gtnhrts.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Hierarchical production tree node inspired by NEI-RecipeTree's MaterialNode.
 * Built alongside the flat execution stages so the RTS GUI can display the entire
 * multi-stage machine/crafting tree, highlight missing leaves in red, and allow
 * clicking any node to pick an alternative recipe directly in NEI.
 */
public final class RecipeTreeNode {
    public final ItemKey item;
    public final int requiredCount;
    public final int fromStockCount;
    public final int craftedCount;
    public final RecipeStep recipe;
    public final WorldStation station;
    public final int batches;
    public final boolean catalyst;
    public final boolean missing;
    public final String statusNote;
    public final List<RecipeTreeNode> children;

    public RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                          RecipeStep recipe, WorldStation station, int batches,
                          boolean catalyst, boolean missing, String statusNote,
                          List<RecipeTreeNode> children) {
        this.item = item;
        this.requiredCount = requiredCount;
        this.fromStockCount = fromStockCount;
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
