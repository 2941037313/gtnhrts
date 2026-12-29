package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.GtnhRtsMod;
import gregtech.common.tileentities.machines.multi.MTETreeFarm;
import gregtech.common.tileentities.machines.multi.MTETreeFarm.Mode;
import net.minecraft.item.ItemStack;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Tree Growth Simulator recipes with a preconfigured, non-genetic sapling and one removable tool. */
final class TreeFarmRecipes {
    private TreeFarmRecipes() {}

    private record Product(Mode mode, ItemKey output) {}

    private static Object field(String name) throws ReflectiveOperationException {
        Field f = MTETreeFarm.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    static ItemKey sapling(String id) {
        if (id == null || id.startsWith("Forestry:")) return null;
        int end = id.lastIndexOf(':');
        if (end <= id.indexOf(':') || id.indexOf(':') < 1) return null;
        try {
            int meta = Integer.parseInt(id.substring(end + 1));
            return meta < 0 || meta >= ItemKey.WILDCARD_META ? null : ItemKey.of(id.substring(0, end), meta);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static List<RecipeStep> index() {
        List<RecipeStep> steps = new ArrayList<>();
        try {
            Map<Product, List<ItemStack>> trees = new LinkedHashMap<>();
            Map<Product, Integer> yields = new LinkedHashMap<>();
            Map<?, ?> multipliers = (Map<?, ?>) field("modeMultiplier");
            ItemStack[][] tools = (ItemStack[][]) field("altToolsForNEI");
            for (var entry : MTETreeFarm.treeProductsMap.entrySet()) {
                ItemKey tree = sapling(entry.getKey());
                if (tree == null || entry.getValue() == null) continue;
                ItemStack sapling = ItemKeyAdapter.toStack(tree);
                if (sapling == null) continue;
                for (var pair : entry.getValue().entrySet()) {
                    Mode mode = pair.getKey();
                    ItemStack output = pair.getValue();
                    if (output == null || output.stackSize <= 0 || output.hasTagCompound()) continue;
                    ItemKey key = ItemKeyAdapter.fromStack(output);
                    if (key == null || !(multipliers.get(mode) instanceof Integer multiplier) || multiplier < 1) continue;
                    // GT's tier multiplier is 2t² - 2t + 5 with t >= 1. Higher-tier yields are collected live.
                    long minimum = 5L * multiplier * output.stackSize;
                    if (minimum > Integer.MAX_VALUE) continue;
                    Product product = new Product(mode, key);
                    trees.computeIfAbsent(product, k -> new ArrayList<>()).add(sapling);
                    yields.merge(product, (int) minimum, Math::min);
                }
            }
            for (var entry : trees.entrySet()) {
                Product product = entry.getKey();
                Mode mode = product.mode();
                if (mode.ordinal() >= tools.length || tools[mode.ordinal()] == null) continue;
                var accepted = new LinkedHashSet<ItemKey>();
                for (var tool : tools[mode.ordinal()]) {
                    if (tool == null || MTETreeFarm.getToolMultiplier(tool, mode) <= 0) continue;
                    ItemKey key = ItemKeyAdapter.fromStack(tool);
                    if (key != null && key.meta != ItemKey.WILDCARD_META) accepted.add(key);
                }
                if (accepted.isEmpty()) continue;
                var spec = IngredientSpec.tool(List.copyOf(accepted), accepted.iterator().next().displayName);
                steps.add(new RecipeStep("tree_growth:" + mode + ":" + product.output().canonicalKey(),
                        RecipeStep.Kind.GT_MACHINE, "gt.recipe.treefarm", 1, -1, 100, List.of(spec),
                        List.of(), false, product.output(), yields.get(product), List.of())
                        .withControllerItems(entry.getValue()));
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unsupported) {
            GtnhRtsMod.LOG.warn("Cannot read GT Tree Growth Simulator products", unsupported);
        }
        return List.copyOf(steps);
    }
}
