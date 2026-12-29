package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeTreeNode;

import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

final class OrderShortcuts {
    record Pattern(ItemKey item, String pin, boolean saved) {
        boolean canSave() { return pin != null && !saved; }

        boolean save(ProductionQueue queue, Runnable refresh) {
            if (!canSave() || queue.hasPattern(item, pin) || !queue.saveEditedPattern(item, pin, null)) return false;
            refresh.run();
            return true;
        }
    }

    static Pattern pattern(ProductionQueue queue, ItemKey item, RecipeTreeNode node, String selected, String last) {
        String pin = last;
        if (node != null && node.recipe != null) {
            var step = node.recipe.physical();
            String choice = PinnedRecipeSpec.matchesExactRecipe(step, selected)
                    && !PinnedRecipeSpec.recipeIdentityOf(selected).isEmpty() ? selected
                    : PinnedRecipeSpec.encodeIndexedChoice(step);
            pin = PinnedRecipeSpec.withStockOnlyInputs(PinnedRecipeSpec.patternFromTree(node, choice),
                    PinnedRecipeSpec.stockOnlyInputs(choice));
        }
        if (pin != null && PinnedRecipeSpec.recipeIdentityOf(pin).isEmpty()) pin = null;
        return new Pattern(item, pin, queue.hasPattern(item, pin));
    }

    static String makeFirst(ItemKey item, int count) {
        return zhEn("先做此项", "Make first") + " ×" + OrderMaterials.amount(item, count);
    }

    static void makeFirst(ProductionQueue queue, ProductionQueue.QueueEntry parent, RecipeTreeNode root,
                          ItemKey item, Consumer<String> navigate, Runnable refresh) {
        makeFirst(queue, parent, root, item, null, navigate, refresh);
    }

    static void makeFirst(ProductionQueue queue, ProductionQueue.QueueEntry parent, RecipeTreeNode root,
                          ItemKey item, RecipeTreeNode selected, Consumer<String> navigate, Runnable refresh) {
        var child = queue.enqueueChild(parent, root, item, selected);
        if (child == null) return;
        queue.clearLastDiagnosticPlan();
        queue.flushQueue();
        navigate.accept("queue");
        refresh.run();
    }

    private OrderShortcuts() {}
}
