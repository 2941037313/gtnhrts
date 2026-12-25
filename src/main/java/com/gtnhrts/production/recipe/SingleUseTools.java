package com.gtnhrts.production.recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 工作台矿辞里可重复用的工具和每批消耗的工具必须分别计料。 */
public final class SingleUseTools {
    private SingleUseTools() {}

    private static final Set<String> KINDS = Set.of("file", "wrench", "crowbar", "wirecutter", "cutter",
            "hammer", "hardhammer", "mallet", "softmallet", "screwdriver", "saw", "knife", "mortar");
    private static final Set<String> CHINESE = Set.of("锉", "锉刀", "扳手", "撬棍", "剪线钳", "剪钳", "锤",
            "硬锤", "软锤", "螺丝刀", "锯", "锯子", "小刀", "研钵");

    public static boolean isSingleUse(ItemKey key) {
        if (key == null || key.isFluid() || key.isSmelteryFluid()) return false;
        String id = key.registryId;
        // GT5U 的 ggfab.items.SingleUseTool：0..7 是工具，30..37 是生产工具用的铸模。
        if ("gregtech:gt.ggfab.d1".equalsIgnoreCase(id) || "ggfab:gt.ggfab.d1".equalsIgnoreCase(id))
            return key.meta >= 0 && key.meta <= 7;
        if (id.contains("metatool") || id.contains("#tic=")) return false;
        int start = id.indexOf(':') + 1;
        if (start < id.length() && "sSoOdD".indexOf(id.charAt(start)) >= 0
                && namedTool(id.substring(start).toLowerCase(Locale.ROOT))) return true;
        // 本地化名称只辅助识别已经注册为工具的第三方物品，防止重命名普通材料改变配方。
        for (var tag : key.oreTags) {
            if (tag == null || !tag.startsWith("craftingTool")) continue;
            String path = id.substring(start).toLowerCase(Locale.ROOT);
            if (path.contains("mold") || path.contains("mould") || path.contains("shape")) return false;
            String name = key.displayName.trim().toLowerCase(Locale.ROOT);
            return namedTool(name) || name.startsWith("一次性") && CHINESE.contains(name.substring(3).trim());
        }
        return false;
    }

    private static boolean namedTool(String text) {
        if (!(text.startsWith("single") || text.startsWith("one") || text.startsWith("disposable"))) return false;
        String compact = text.replace("_", "").replace("-", "").replace(".", "").replace(" ", "");
        for (String prefix : List.of("singleuse", "oneuse", "disposable")) {
            if (compact.startsWith(prefix) && KINDS.contains(compact.substring(prefix.length()))) return true;
        }
        return false;
    }

    static boolean hasDisposableInput(List<IngredientSpec> inputs) {
        nextInput:
        for (IngredientSpec input : inputs) {
            if (input == null || input.isProgrammedCircuit || input.alternatives.isEmpty()) continue;
            for (var item : input.alternatives) if (!isSingleUse(item)) continue nextInput;
            return true;
        }
        return false;
    }

    /** 同一个配方可同时有锯和锤。每个工具格独立选择，保留混用及手动选择的可能。 */
    static List<RecipeStep> split(RecipeStep original) {
        if (!original.isCraftingRecipe() || original.beforeToolSplit() != null) return null;
        List<RecipeStep> choices = null;
        for (int i = 0; i < original.inputs.size(); i++) {
            IngredientSpec input = original.inputs.get(i);
            if (input == null || !input.nonConsumed || input.isProgrammedCircuit
                    || input.alternatives.stream().noneMatch(SingleUseTools::isSingleUse)) continue;
            // 只有工作台会拆工具格。拒绝越过九宫格上限的异常工具布局，避免为无效配方展开组合。
            if (original.inputs.size() > 9) return List.of();
            List<ItemKey> reusable = new ArrayList<>();
            List<ItemKey> spent = new ArrayList<>();
            for (var item : input.alternatives) {
                if (item != null) (isSingleUse(item) ? spent : reusable).add(item);
            }
            List<RecipeStep> prior = choices == null ? List.of(original) : choices;
            choices = new ArrayList<>();
            if (!reusable.isEmpty()) {
                var tool = IngredientSpec.tool(reusable, reusable.get(0).displayName);
                for (var step : prior) choices.add(replace(step, original, i, tool));
            }
            var material = IngredientSpec.consumedAny(spent, Math.max(1, input.count), spent.get(0).displayName);
            for (var step : prior) choices.add(replace(step, original, i, material));
        }
        return choices;
    }

    private static RecipeStep replace(RecipeStep current, RecipeStep original, int index, IngredientSpec replacement) {
        var inputs = new ArrayList<>(current.inputs);
        var grid = new ArrayList<>(current.craftingGrid);
        var old = inputs.set(index, replacement);
        for (int i = 0; i < grid.size(); i++) {
            var cell = grid.get(i);
            if (cell == null || !cell.nonConsumed || !cell.alternatives.equals(old.alternatives)) continue;
            grid.set(i, replacement);
            break;
        }
        return original.withToolChoice(inputs, grid);
    }
}
