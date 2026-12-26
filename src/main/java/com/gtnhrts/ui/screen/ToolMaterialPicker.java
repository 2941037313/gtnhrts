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
    private static final int PITCH = 40;
    private Option selected;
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
        return byMaterial.values().stream().sorted(Comparator.comparingInt(Option::missing)
                .thenComparingInt(o -> {
                    int index = COMMON.indexOf(o.material());
                    return index < 0 ? COMMON.size() : index;
                })).toList();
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

    String selection() { return selected == null ? "" : selected.material(); }

    boolean applySelection() {
        return selected != null && filter.equals(query()) && finish(selected.material());
    }

    private static int columns(int width) {
        return Math.max(1, (width - InventoryLayout.SCROLLBAR) / 120);
    }

    CommanderBounds bounds(int screenW, int screenH) {
        int w = Math.min(options.size() > 3 ? 524 : 388, screenW - 24);
        int cols = columns(w - 12);
        int rows = Math.max(1, (options.size() + cols - 1) / cols);
        int h = Math.min(screenH - 24, 124 + (options.size() > 16 ? 32 : 0) + Math.min(6, rows) * PITCH);
        return new CommanderBounds((screenW - w) / 2, (screenH - h) / 2, w, h);
    }

    void build(CommanderWidgets k, Consumer<String> toast, Runnable close) {
        var head = k.header.inset(k.pad, 0);
        String title = zhEn(role.title() + "用什么材料？", "Material for " + role.title().toLowerCase(Locale.ROOT));
        k.title(head, (order ? zhEn("首次补做 · ", "First replacement · ") : "") + title);
        var foot = k.body.bottom(30);
        k.button(foot.cell(0,2,6), order ? zhEn("取消（暂停任务）", "Cancel and pause") : zhEn("取消", "Cancel"),
                Style.OUTLINE, close);
        var body = k.body.above(36);
        if (body.h() >= PITCH + (options.size() > 16 ? 32 : 0) + 38) {
            String tip = order ? zhEn("选一次后记住，可在「设置 › 合成」中更改。", "Saved for next time. Change it in Settings › Crafting.")
                    : zhEn("仅在缺少普通工具时补做。已有兼容工具仍会优先使用。", "Existing compatible tools are used before crafting replacements.");
            k.paint(body.top(18), (w,h,over) -> {
                text(tip, 3,0,w - 6,h,11,k.colors.muted);
                if (over) k.tooltip(tip);
            });
            k.paint(body.below(18).top(18), (w,h,over) -> {
                strong(zhEn("普通工具", "Standard tools"), 3,0,w / 2,h,11,k.colors.ink);
                right(zhEn("按原料缺口从少到多", "Smallest shortages first"),w / 3,0,w - w / 3 - 4,h,11,k.colors.muted);
            });
            body = body.below(38);
        }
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
        if (selected != null && !shown.contains(selected)) selected = null;
        k.button(foot.cell(1,2,6), order ? zhEn("使用并继续", "Use and continue") : zhEn("保存选材", "Save material"),
                null, Style.PRIMARY, selected == null ? zhEn("请先选择材料", "Select a material") : name(selection()),
                selected == null ? null : () -> {
                    if (applySelection()) close.run();
                    else toast.accept(zhEn("保存失败，请重试", "Could not save. Try again."));
                });
        if (shown.isEmpty()) {
            String message = options.isEmpty() ? zhEn("没有可用配方", "No recipes available")
                    : zhEn("没找到这种材料", "No matching materials");
            k.paint(body.top(PITCH), (w,h,over) -> center(message, 0,0,w,h,12,k.colors.muted));
            return;
        }
        int width = (body.w() - InventoryLayout.SCROLLBAR) / columns(body.w());
        k.root.child(VirtualGrid.items(k, body, shown, position, width, PITCH, 24, 5, 8,
                (icon, option) -> icon.show(option.recipe.primaryOutput, ignored -> option.recipe.toolIcon()),
                (option, w, h, over) -> {
                    boolean picked = selected == option;
                    CommanderWidgets.tileBackground(k.colors, 1, 1, w - 2, h - 2, over, picked);
                    String label = name(option.material());
                    boolean ready = option.missing() == 0;
                    String status = ready ? zhEn("原料齐全", "In stock") : zhEn("还缺 " + option.missing() + " 件", "Short " + option.missing());
                    strong(label,33,2,w - 38,h/2,12,over || picked ? k.colors.accent : k.colors.ink);
                    text(status,33,h/2,w - 38,h/2 - 2,11,ready ? k.colors.trmOk() : k.colors.trmWarn());
                    if (over) k.tooltip(label + " · " + status);
                }, (option, mouse) -> {
                    if (mouse == 0 && filter.equals(query())) selected = option;
                }));
    }
}
