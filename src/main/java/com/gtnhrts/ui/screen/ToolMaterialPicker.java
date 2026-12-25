package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.GtCraftTools.Role;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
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
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 沿用设置窗口和物品控件。只在打开时取一次可读库存，点击后由执行端重新核算。 */
final class ToolMaterialPicker {
    record Option(RecipeStep recipe, int missing) {
        String material() { return recipe.toolMaterial(); }
    }

    private final Role role;
    private final List<Option> options;
    private final boolean order;
    private Predicate<String> choose;
    static final String SEARCH_ID = "tool_material";
    private static final int PITCH = 32;
    private static final List<String> COMMON = List.of("Iron", "Steel", "Bronze", "Copper", "Wood", "Rubber", "Flint", "Stone");
    private final VirtualGrid.Position position = new VirtualGrid.Position();
    private LiquidWidgets.TextInput search;
    private String filter = "";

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
            int missing = 0;
            var spent = new LinkedHashMap<ItemKey, Integer>();
            for (var need : needs.entrySet()) {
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
                    if (have < need.getValue()) spent.merge(key,
                            Math.min(count, need.getValue() - (int) have), Integer::sum);
                    have += count;
                }
                missing += (int) Math.max(0, need.getValue() - have);
            }
            var choice = new Option(recipe, missing);
            byMaterial.merge(choice.material(), choice, (a, b) -> a.missing <= b.missing ? a : b);
        }
        // This is only the order of the buttons. Never substitute a material or change the saved pin.
        return byMaterial.values().stream().sorted(Comparator.comparing((Option o) -> o.missing > 0)
                .thenComparingInt(o -> {
                    int index = COMMON.indexOf(o.material());
                    return index < 0 ? COMMON.size() : index;
                }).thenComparingInt(Option::missing)).toList();
    }

    static String name(String material) {
        // GregTech.lang can still be English on a Chinese client. Keep material IDs out of the label.
        String label = RtsI18n.tr("gui.gtnhrts.tool.material." + material.toLowerCase(Locale.ROOT), "");
        if (!label.isBlank()) return label;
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

    String query() { return search == null ? "" : search.value.trim().toLowerCase(Locale.ROOT); }

    private static int columns(int width) {
        return Math.max(1, (width - InventoryLayout.SCROLLBAR) / 120);
    }

    CommanderBounds bounds(int screenW, int screenH) {
        int w = Math.min(options.size() > 3 ? 524 : 388, screenW - 24);
        int cols = columns(w - 12);
        int rows = Math.max(1, (options.size() + cols - 1) / cols);
        int h = Math.min(screenH - 24, 42 + (options.size() > 16 ? 32 : 0) + Math.min(6, rows) * PITCH);
        return new CommanderBounds((screenW - w) / 2, (screenH - h) / 2, w, h);
    }

    void build(CommanderWidgets k, Consumer<String> toast, Runnable close) {
        var head = k.header.inset(k.pad, 0);
        int cancel = order ? 118 : 66;
        String title = zhEn(role.title() + "用什么材料？", "Material for " + role.title().toLowerCase(Locale.ROOT));
        k.title(head.before(cancel + 4), title);
        k.button(head.right(cancel).inset(0, 3), order ? zhEn("取消并暂停任务", "Cancel and pause") : zhEn("返回", "Back"),
                Style.TEXT, close);
        var body = k.body;
        if (options.size() > 16) {
            if (search == null) {
                search = k.ui.registerInput(SEARCH_ID, "", zhEn("搜材料", "Search materials"), 64);
                search.value = "";
                search.syncCaret();
            }
            k.content(body.top(28), (x,y,w,h,mx,my) -> k.ui.drawTextInputWithIcon(search, x, y, w, h, Icon.SEARCH));
            body = body.below(32);
        }
        String query = query();
        if (!filter.equals(query)) {
            position.startAt(0);
            filter = query;
        }
        var shown = options.stream().filter(o -> query.isEmpty() || DeviceCatalog.matches(name(o.material()), query)
                || o.material().toLowerCase(Locale.ROOT).contains(query)).toList();
        if (shown.isEmpty()) {
            String message = options.isEmpty() ? zhEn("没有可用配方", "No recipes available")
                    : zhEn("没找到这种材料", "No matching materials");
            k.paint(body.top(PITCH), (w,h,over) -> center(message, 0,0,w,h,12,k.colors.muted));
            return;
        }
        int width = (body.w() - InventoryLayout.SCROLLBAR) / columns(body.w());
        k.root.child(VirtualGrid.items(k, body, shown, position, width, PITCH, 22, 5, 5,
                (icon, option) -> icon.show(option.recipe.primaryOutput, ignored -> option.recipe.toolIcon()),
                (option, w, h, over) -> {
                    CommanderWidgets.tileBackground(k.colors, 1, 1, w - 2, h - 2, over, false);
                    String label = name(option.material());
                    strong(label, 32, 0, w - 36, h, 12, over ? k.colors.accent : k.colors.ink);
                    if (over && com.gtnhrts.ui.glass.RtsTrueTypeFont.bold(12).width(label) > w - 36) k.tooltip(label);
                }, (option, mouse) -> {
                    if (mouse != 0 || !filter.equals(query())) return;
                    if (finish(option.material())) close.run();
                    else toast.accept(zhEn("保存失败，请重试", "Could not save. Try again."));
                }));
    }
}
