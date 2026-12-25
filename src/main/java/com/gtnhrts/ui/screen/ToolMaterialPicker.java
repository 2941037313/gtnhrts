package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.GtCraftTools.Role;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.world.StationRegistry;
import gregtech.api.enums.Materials;
import net.minecraft.client.Minecraft;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 沿用设置窗口和物品控件。只在打开时取一次可读库存，点击后由执行端重新核算。 */
final class ToolMaterialPicker {
    record Option(RecipeStep recipe, String supplies, int missing) {
        String material() { return recipe.toolMaterial(); }
    }

    private final Role role;
    private final List<Option> options;
    private final boolean order;
    private Predicate<String> choose;

    ToolMaterialPicker(Role role, boolean order, Predicate<String> choose) {
        this(role, order, choose, options(role, InGameRecipeSource.get().enabledProductionRecipes(role.key()),
                StationRegistry.get().collectAvailableStock(Minecraft.getMinecraft().thePlayer)));
    }

    ToolMaterialPicker(Role role, boolean order, Predicate<String> choose, List<Option> options) {
        this.role = role;
        this.order = order;
        this.choose = choose;
        this.options = options;
    }

    static List<Option> options(Role role, List<RecipeStep> recipes, Map<ItemKey, Integer> stock) {
        var byMaterial = new LinkedHashMap<String, Option>();
        for (var recipe : recipes) {
            if (!role.ordinary(recipe.primaryOutput) || !recipe.isCraftingRecipe() || recipe.toolMaterial() == null) continue;
            var needs = new LinkedHashMap<List<ItemKey>, Integer>();
            for (var input : IngredientSpec.allocationOrder(recipe.inputs)) {
                if (!input.nonConsumed && !input.isProgrammedCircuit && !input.alternatives.isEmpty())
                    needs.merge(input.alternatives, input.count, Integer::sum);
            }
            var supplies = new StringJoiner(" · ");
            int missing = 0;
            var spent = new LinkedHashMap<ItemKey, Integer>();
            for (var need : needs.entrySet()) {
                ItemKey sample = need.getKey().get(0);
                long have = 0;
                // 大型 ME 网络下常用的精确材料只做哈希查询。
                var candidates = new LinkedHashSet<ItemKey>();
                for (var alt : need.getKey()) {
                    if (alt.meta == ItemKey.WILDCARD_META) {
                        for (var key : stock.keySet()) if (key.matches(alt)) candidates.add(key);
                    } else candidates.add(alt);
                }
                for (var key : candidates) {
                    int count = stock.getOrDefault(key, 0) - spent.getOrDefault(key, 0);
                    if (count <= 0) continue;
                    if (have == 0) sample = key;
                    if (have < need.getValue()) spent.merge(key,
                            Math.min(count, need.getValue() - (int) have), Integer::sum);
                    have += count;
                }
                missing += (int) Math.max(0, need.getValue() - have);
                supplies.add(sample.displayName + " " + have + "/" + need.getValue());
            }
            var choice = new Option(recipe, supplies.toString(), missing);
            byMaterial.merge(choice.material(), choice, (a, b) -> a.missing <= b.missing ? a : b);
        }
        return byMaterial.values().stream().sorted(Comparator.comparingInt(Option::missing)).toList();
    }

    static String name(String material) {
        try {
            var gt = Materials.get(material);
            if (gt != null && gt != Materials._NULL) return gt.getLocalizedNameForItem("%material");
        } catch (RuntimeException | LinkageError ignored) {}
        return material;
    }

    // 保存失败继续留在选材页。关闭、Esc 和屏幕销毁共用同一次取消。
    boolean finish(String material) {
        if (choose == null) return true;
        if (material != null && options.stream().noneMatch(o -> o.material().equals(material))) return false;
        if (!choose.test(material)) return false;
        choose = null;
        return true;
    }

    void build(CommanderWidgets k, Consumer<String> toast, Runnable close) {
        var head = k.header.inset(k.pad, 0);
        k.title(head.before(108), role.title() + zhEn(" · 选择补做材料", " · Replacement material"));
        k.button(head.right(104).inset(0, 3), order ? zhEn("取消并暂停", "Pause") : zhEn("返回", "Back"),
                Style.OUTLINE, close);
        var body = k.body.inset(k.pad, 0);
        k.hit(body.top(25), (w, h, over) -> text(options.isEmpty()
                ? zhEn("没有可用的手动工具配方，请检查禁用的配方。", "No manual recipe available. Check disabled recipes.")
                : zhEn("直接用料（现有 / 需要） · 本存档记住选择，可在设置中更改",
                        "Inputs (stock / needed) · Saved for this world. Change in Settings."),
                4, 0, w - 8, h, 12, k.colors.ink), null);
        k.list("tool-" + role.name(), body.below(26), options.size(), i -> {
            var option = options.get(i);
            var label = name(option.material());
            return k.action(body.w() - 9, 46, (w, h, over) -> {
                if (over) rect(0, 1, w, h - 2, 5, k.colors.hover);
                strong(label, 41, 2, w - 142, 21, 14, k.colors.ink);
                right(order ? zhEn("选择并继续", "Use & resume") : zhEn("记住", "Save"),
                        w - 102, 2, 94, 21, 12, k.colors.accent);
                text(option.supplies, 41, 23, w - 48, 20, 12, option.missing == 0 ? k.colors.accent : k.colors.ink);
                if (over) k.tooltip(label + "\n" + option.supplies);
            }, mouse -> {
                if (mouse != 0) return;
                if (finish(option.material())) close.run();
                else toast.accept(zhEn("材料未保存，请重试或取消。", "Could not save. Retry or cancel."));
            }).child(display(option.recipe.primaryOutput, option.recipe.toolIcon(), 32).pos(3, 7));
        });
    }
}
