package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.CircuitIngredient;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

record RecipeAlternatives(RecipeStep indexed, String prior, int slot, List<Option> options) {
    record Option(ItemKey item, int stock, int need, boolean selected) {}

    static final int WIDTH = 40, ROW = 36;

    record Layout(int left, int top, int rows, int first) {
        boolean contains(int x, int y) {
            return x >= left && x < left + WIDTH && y >= top && y < top + height();
        }
        int height() { return rows * ROW + 4; }
    }

    static int menuLeft(int anchor, int min, int max, int width) {
        return Math.max(min + WIDTH, Math.min(anchor, max - width));
    }

    Layout layout(int x, int y, int height, int first) {
        int rows = Math.min(options.size(), Math.max(1, (height - 4) / ROW));
        return new Layout(x - WIDTH, y, rows, Math.max(0, Math.min(first, options.size() - rows)));
    }

    static RecipeTreeNode parent(RecipeTreeNode root, RecipeTreeNode child) {
        if (root == null || root == child) return null;
        for (var input : root.children) {
            if (input == child) return root;
            var found = parent(input, child);
            if (found != null) return found;
        }
        return null;
    }

    /** Allocation can reorder slots and split one flexible slot across several stacks. */
    private static int inputSlot(RecipeTreeNode parent, RecipeTreeNode child) {
        var step = parent.recipe;
        var slots = new ArrayList<Integer>();
        for (int i = 0; i < step.inputs.size(); i++) {
            var input = step.inputs.get(i);
            if (input != null && !input.isProgrammedCircuit && (input.count > 0 || input.nonConsumed)) slots.add(i);
        }
        slots.sort(Comparator.comparingInt(i -> step.inputs.get(i).allocationPriority()));
        int cursor = 0;
        for (int index : slots) {
            var input = step.inputs.get(index);
            long needed = input.nonConsumed ? 1 : (long) input.count * Math.max(1, parent.batches);
            do {
                if (cursor >= parent.children.size()) return -1;
                var part = parent.children.get(cursor++);
                if (!input.accepts(part.item)) return -1;
                if (part == child) {
                    if (step == step.physical()) return index;
                    return step.physical().inputs.indexOf(input);
                }
                needed -= part.requiredCount;
            } while (needed > 0 && parent.children.size() > slots.size() && !input.nonConsumed);
        }
        return -1;
    }

    static RecipeAlternatives collect(RecipeTreeNode parent, RecipeTreeNode child, RecipeStep indexed,
                                      String pin, Map<ItemKey, Integer> stock) {
        return collect(parent, child, indexed, pin, stock, List::of);
    }

    static RecipeAlternatives collect(RecipeTreeNode parent, RecipeTreeNode child, RecipeStep indexed,
                                      String pin, Map<ItemKey, Integer> stock,
                                      java.util.function.Supplier<List<ItemKey>> variants) {
        if (parent == null || parent.recipe == null || indexed == null
                || !indexed.sameIndexedRecipe(parent.recipe.physical()))
            return null;
        int slot = inputSlot(parent, child);
        if (slot < 0 || slot >= indexed.inputs.size()) return null;
        var input = indexed.inputs.get(slot);
        if (input.isProgrammedCircuit || !input.accepts(child.item)) return null;
        var draft = new PatternInputs(indexed, List.of(indexed), pin);
        if (!draft.editable(slot)) return null;
        var items = new ArrayList<Option>();
        var available = new ArrayList<>(stock.keySet());
        available.add(child.item);
        if (draft.hasWildcard(slot)) available.addAll(variants.get());
        for (var choice : draft.choices(slot, available)) {
            ItemKey item = choice.item();
            int need = input.nonConsumed ? 1 : RecipeStock.multiply(input.count, Math.max(1, parent.batches));
            items.add(new Option(item, RecipeStock.count(stock, item), need, item.equals(child.item)));
        }
        items.sort(Comparator.comparingInt(Option::stock).reversed()
                .thenComparing(o -> CircuitIngredient.generic(o.item)));
        return items.size() < 2 ? null : new RecipeAlternatives(indexed, pin, slot, List.copyOf(items));
    }

    // 旧订单可能正指向已隐藏的材料，仍保留切回正常材料的入口。
    RecipeAlternatives visible(java.util.function.Predicate<ItemKey> hidden) {
        var choices = options.stream().filter(o -> o.stock > 0 || !hidden.test(o.item)).toList();
        if (choices.isEmpty() || choices.size() == 1 && choices.get(0).selected) return null;
        return choices.size() == options.size() ? this : new RecipeAlternatives(indexed, prior, slot, choices);
    }

    String pin(Option option) {
        return options.contains(option) ? PinnedRecipeSpec.switchInput(indexed, prior, slot, option.item) : null;
    }
}
