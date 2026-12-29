package com.gtnhrts.production.recipe;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 匠魂一次只换一个部件。每步锁定原工具、所需部件和换件前后的 NBT 指纹。
 * 配方只属于本笔订单，随队列预览、执行和中断恢复传递，不注册到全局配方表。
 */
public record ToolReplacement(ItemKey original, ItemKey part, ItemKey result, String before, String after,
                              int inputSlot, int inventorySlot) {
    public ToolReplacement {
        if (inputSlot < 2 || inputSlot > 4) throw new IllegalArgumentException("Invalid station input");
        if (inventorySlot < 0 || inventorySlot >= 36) throw new IllegalArgumentException("Invalid inventory slot");
    }
    private static final String PREFIX = "tic_replace:";

    public static boolean isReplacement(String id) {
        return id != null && id.startsWith(PREFIX);
    }

    // 恢复文件已有“目标 -> 配方 ID”字段。这里仅保存合成所需的纯数据，后台规划不读背包。
    public String recipeId() {
        return PREFIX + String.join("|", original.canonicalKey(), part.canonicalKey(), before, after, Integer.toString(inputSlot),
                Integer.toString(inventorySlot),
                URLEncoder.encode(original.displayName, StandardCharsets.UTF_8),
                URLEncoder.encode(part.displayName, StandardCharsets.UTF_8));
    }

    private static ItemKey key(String canonical, String name) {
        ItemKey key = ItemKey.fromCanonicalKey(canonical);
        if (key == null || !canonical.equals(key.canonicalKey())) throw new IllegalArgumentException(canonical);
        return ItemKey.of(key.registryId, key.meta, URLDecoder.decode(name, StandardCharsets.UTF_8));
    }

    public static ToolReplacement read(ItemKey target, String id) {
        if (!isReplacement(id)) return null;
        String[] fields = id.substring(PREFIX.length()).split("\\|", -1);
        if (fields.length != 8) return null;
        try {
            ItemKey tool = key(fields[0], fields[6]);
            ItemKey part = key(fields[1], fields[7]);
            int split = tool.registryId.indexOf("#tic=");
            if (split <= 0 || !target.registryId.startsWith(tool.registryId.substring(0, split + 5))
                    || tool.equals(target) || fields[2].isEmpty() || fields[3].isEmpty()) return null;
            return new ToolReplacement(tool, part, target, fields[2], fields[3],
                    Integer.parseInt(fields[4]), Integer.parseInt(fields[5]));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private RecipeStep recipe() {
        return new RecipeStep(recipeId(), RecipeStep.Kind.TIC_TOOL_ASSEMBLY,
                inputSlot == 4 ? "tconstruct:tool_forge" : "tconstruct:tool_station",
                0, -1, 5, List.of(IngredientSpec.consumed(original, 1), IngredientSpec.consumed(part, 1)),
                List.of(), false, result, 1, List.of());
    }

    /** 从恢复记录倒推原始工具，逐步核对前后指纹，最多四个部件。 */
    public static List<ToolReplacement> route(ItemKey target, Map<String, String> pins) {
        List<ToolReplacement> order = new ArrayList<>(4);
        ItemKey current = target;
        while (isReplacement(pins.get(current.canonicalKey()))) {
            ToolReplacement swap = read(current, pins.get(current.canonicalKey()));
            if (swap == null || order.size() >= 4 || (!order.isEmpty() && !order.get(0).before.equals(swap.after))) {
                return List.of();
            }
            order.add(0, swap);
            current = swap.original;
        }
        return order;
    }

    /** 仅恢复订单可从半成品继续。相同材质的备用工具不代表原件还在。 */
    public static int nextStep(List<ToolReplacement> route, String selected, Set<String> fingerprints, boolean resume) {
        if (route.isEmpty()) return -1;
        // 原格的半成品比其他格中完全相同的备用原件更能说明进度。
        if (resume) {
            for (int i = 0; i < route.size(); i++) {
                if (route.get(i).after.equals(selected)) return i + 1;
            }
        }
        if (fingerprints.contains(route.get(0).before)) return 0;
        if (resume) {
            for (int i = 0; i < route.size(); i++) {
                if (fingerprints.contains(route.get(i).after)) return i + 1;
            }
        }
        return -1;
    }

    /** 旧工具只取库存。对原件禁用新造，其余零件沿用原配方源和禁用设置。 */
    static IRecipeSource forOrder(ItemKey target, int count, Map<String, String> pins, IRecipeSource source,
                                  Map<ItemKey, Integer> stock) {
        if (pins == null || pins.isEmpty() || !isReplacement(pins.get(target.canonicalKey()))) return source;
        List<ToolReplacement> order = route(target, pins);
        if (count != 1 || order.isEmpty()) return item -> List.of();
        Map<ItemKey, RecipeStep> steps = new LinkedHashMap<>();
        for (ToolReplacement swap : order) steps.put(swap.result, swap.recipe());
        ItemKey original = order.get(0).original;
        if (stock.getOrDefault(original, 0) > 0) {
            // 避免另一把材质相同的工具让规划器跳过前几次换件。
            for (ItemKey intermediate : steps.keySet()) if (!intermediate.equals(target)) stock.remove(intermediate);
        }
        return new IRecipeSource() {
            @Override public RecipeCostGraph costGraph(List<com.gtnhrts.world.WorldStation> stations) {
                return source.costGraph(stations);
            }

            @Override
            public List<RecipeStep> findRecipesProducing(ItemKey item) {
                if (item.equals(original)) return List.of();
                RecipeStep step = steps.get(item);
                return step != null ? List.of(step) : source.findRecipesProducing(item);
            }

            @Override
            public DisabledRecipes disabledRecipes() {
                return source.disabledRecipes();
            }
        };
    }
}
