package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.InventoryQuery;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;

import java.util.*;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** 只编辑索引中真实存在的配方。点击保存前，草稿不改变生产规则。 */
final class PatternEditor {
    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final LiquidCommanderScreen host;
    private final LiquidWidgets.TextInput search;
    private String lastSearch = "";
    private List<NeiFavoriteRecipes.SavedRecipe> lastLibrary;
    private List<NeiFavoriteRecipes.SavedRecipe> filtered = List.of();
    private ItemKey target;
    private List<RecipeStep> recipes = List.of();
    private RecipeStep recipe;
    private String pin;
    private boolean substitutes;
    private long revision;
    private boolean narrow;
    private record View(List<NeiFavoriteRecipes.SavedRecipe> saved, String query, ItemKey target,
                        RecipeStep recipe, Map<Integer, ItemKey> choices, boolean substitutes, String pin) {}
    private final Map<Integer, ItemKey> choices = new HashMap<>();

    PatternEditor(LiquidWidgets ui, Consumer<String> toast, LiquidCommanderScreen host) {
        this.ui = ui;
        this.toast = toast;
        this.host = host;
        search = ui.registerInput("pattern_search", "", zhEn("搜索物品、机器或来源", "Item, machine or source"), 96);
    }

    void load(ItemKey item, String requested) {
        if (item == null) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            toast.accept(zhEn("正在读取配方，请稍后再选", "Recipes are loading"));
            return;
        }
        target = item;
        recipes = ProductionPlanner.diagnosticRecipeChoices(item, source);
        revision = source.getIndexRevision();
        select(null, null);
        for (RecipeStep step : recipes) {
            if (PinnedRecipeSpec.matchesExactRecipe(step, requested)) {
                select(step, requested);
                return;
            }
        }
        toast.accept(zhEn("找不到收藏的配方，请重新选择", "Select a matching recipe"));
    }

    private void select(RecipeStep step, String imported) {
        recipe = step;
        choices.clear();
        pin = imported;

        if (step == null) return;
        substitutes = imported == null || PinnedRecipeSpec.encodeIndexedChoice(step).equals(imported);
        RecipeStep focused = substitutes ? step : PinnedRecipeSpec.narrowStepToPinnedInputs(step, imported);
        for (int i = 0; i < focused.inputs.size(); i++) {
            var input = focused.inputs.get(i);
            if (input != null && !input.alternatives.isEmpty()) choices.put(i, input.alternatives.get(0));
        }
    }

    private String selectedPin() {
        if (pin != null) return pin;
        if (substitutes) return PinnedRecipeSpec.encodeIndexedChoice(recipe);
        List<PinnedRecipeSpec.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < recipe.inputs.size(); i++) {
            if (choices.containsKey(i)) inputs.add(PinnedRecipeSpec.SlotInput.single(choices.get(i), recipe.inputs.get(i).count));
        }
        return PinnedRecipeSpec.encodeWithFocusedInputs(recipe, inputs);
    }

    private void submit(boolean order) {
        if (recipe == null || revision != InGameRecipeSource.get().getIndexRevision()) {
            toast.accept(zhEn("请重新选择配方", "Select the recipe again"));
            return;
        }
        String selected = selectedPin();
        if (!substitutes) {
            var checked = PinnedRecipeSpec.narrowStepToPinnedInputs(recipe, selected);
            for (var entry : choices.entrySet()) {
                var alternatives = checked.inputs.get(entry.getKey()).alternatives;
                if (alternatives.size() != 1 || !alternatives.contains(entry.getValue())) {
                    toast.accept(zhEn("无法指定这种材料，请换一种或允许替代", "Cannot lock this material. Allow substitutions or choose again."));
                    return;
                }
            }
        }
        if (order) {
            host.openQuantityPicker(target, ItemKeyAdapter.toStack(target), selected);
            return;
        }
        if (!ProductionQueue.get().savePattern(target, selected)) {
            toast.accept(zhEn("样板未保存，请检查配方", "Pattern could not be saved"));
            return;
        }
        pin = selected;
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已保存样板 · ", "Pattern saved · ") + recipe.primaryOutput.displayName);
    }

    private void chooseRecipe(int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (RecipeStep step : recipes) {
            options.add(LiquidWidgets.MenuOption.recipe(RecipeMenuRow.of(step, null), step == recipe, () -> {
                select(step, null);
                ui.closePopup();
            }));
        }
        if (!options.isEmpty()) ui.openRecipeMenu("editor_recipes", x, y, zhEn("选择配方", "Select recipe"), List.of(), options);
        else toast.accept(zhEn("没有可用的配方", "No executable recipe"));
    }

    private void chooseMaterial(int input, int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (ItemKey item : recipe.inputs.get(input).alternatives) {
            if (item == null || item.meta == ItemKey.WILDCARD_META) continue;
            options.add(new LiquidWidgets.MenuOption(item.displayName, "", null,
                    item.equals(choices.get(input)), false, false, () -> {
                choices.put(input, item);
                substitutes = false;
                pin = null;
            }));
        }
        if (!options.isEmpty()) ui.openContextMenu("editor_material", x, y, zhEn("指定材料", "Material"), options);
    }

    private void orderSaved(NeiFavoriteRecipes.SavedRecipe saved) {
        ItemKey key = ItemKey.fromCanonicalKey(saved.key);
        String chosen = saved.recipePin();
        if (key == null || chosen == null || chosen.isBlank() || NeiFavoriteRecipes.savedRecipes().stream()
                .noneMatch(current -> current.isPattern() == saved.isPattern() && current.key.equals(saved.key)
                        && chosen.equals(current.recipePin()))) {
            toast.accept(zhEn("配方已变化，请重新选择", "Recipe unavailable or changed. Select again."));
            return;
        }
        host.openQuantityPicker(key, saved.icon, chosen);
    }

    static boolean matches(String query, String name, String key, String detail) {
        String text = (name + " " + key + " " + detail).toLowerCase(Locale.ROOT);
        for (String word : query.trim().toLowerCase(Locale.ROOT).split("\\s+")) {
            if (!text.contains(word)) return false;
        }
        return true;
    }

    Object prepare() {
        String query = search.value.trim();
        var all = NeiFavoriteRecipes.savedRecipes();
        if (all != lastLibrary || !query.equals(lastSearch)) {
            if (!query.equals(lastSearch)) ui.setScrollOffset("pattern_library", 0);
            lastSearch = query;
            lastLibrary = all;
            var parsed = InventoryQuery.parse(query);
            filtered = query.isEmpty() ? all : all.stream().filter(saved -> {
                String name = displayName(saved);
                if (matches(query, name, saved.key, saved.description())) return true;
                var key = ItemKey.fromCanonicalKey(saved.key);
                return key != null && parsed.acceptsMod(key)
                        && parsed.matches(ItemKey.of(key.registryId, key.meta, name), saved.isPattern(), 0);
            }).toList();
        }
        return new View(filtered, query, target, recipe, Map.copyOf(choices), substitutes, pin);
    }

    private String displayName(NeiFavoriteRecipes.SavedRecipe saved) {
        if (saved.icon != null) return saved.icon.getDisplayName();
        var key = ItemKey.fromCanonicalKey(saved.key);
        return key == null ? zhEn("无法识别的物品", "Unknown item") : key.displayName;
    }

    boolean back() {
        if (!narrow || target == null) return false;
        clear();
        return true;
    }

    private void clear() {
        target = null;
        recipes = List.of();
        select(null, null);
    }

    void build(CommanderWidgets k, CommanderBounds area) {
        narrow = area.w() < 576;
        int leftWidth = narrow ? area.w() : area.w() * 43 / 100;
        if (!narrow || target == null) library(k, area.left(leftWidth));
        if (!narrow || target != null) edit(k, narrow ? area : area.after(leftWidth + k.pad));
    }

    private void library(CommanderWidgets k, CommanderBounds area) {
        k.content(area.top(32), (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(search, x, y, w, h, Icon.SEARCH));
        var list = area.below(38);
        if (filtered.isEmpty()) {
            String empty = lastSearch.isEmpty() ? zhEn("还没有样板或收藏", "No patterns or favorites")
                    : zhEn("没有匹配的配方", "No matching recipes");
            k.paint(list.top(34), (w,h,over) -> center(empty, 0,0,w,h,13,k.colors.muted));
            if (narrow && lastSearch.isEmpty()) tip(k, list.below(40).inset(k.pad));
            return;
        }
        var saved = filtered;
        k.list("pattern_library", list, saved.size(), index -> savedRow(k, saved.get(index), list.w() - 9));
    }

    private IWidget savedRow(CommanderWidgets k, NeiFavoriteRecipes.SavedRecipe saved, int width) {
        var p = k.colors;
        int height = 40, icon = height - 12;
        var row = Flow.row().size(width, height);
        var item = ItemKey.fromCanonicalKey(saved.key);
        boolean picked = target != null && target.canonicalKey().equals(saved.key)
                && Objects.equals(pin, saved.recipePin());
        var name = displayName(saved);
        var open = k.action(width - 62, height, (w,h,over) -> {
            if (over || picked) rect(0,1,w,h - 2,4,picked ? p.trmAccentSoft() : p.hover);
            rect(0,h - 1,w,1,0,p.trmHairline());
            strong(name, icon + 9, 1, w - icon - 10, 20, 13, p.ink);
            text(saved.description(), icon + 9, 20, w - icon - 10, 18, 11, p.muted);
            if (over) ui.deferTooltip(name, saved.description(), host.pointerX(), host.pointerY());
        }, mouse -> {
            if (mouse == 0) load(item, saved.recipePin());
            else if (mouse == 1 && saved.icon != null) NeiBridge.openRecipesFor(saved.icon);
        });
        row.child(open.child(display(item, saved.icon, icon).pos(3, (height - icon) / 2)));
        row.child(k.action(31, height, (w,h,over) -> {
            RtsIcons.draw(Icon.PLUS, w / 2d, h / 2d, 16, over ? p.accent : p.ink);
            if (over) k.tooltip(zhEn("用这个配方合成", "Craft with this recipe"));
        }, mouse -> { if (mouse == 0) orderSaved(saved); }));
        String action = saved.isPattern() ? zhEn("删除样板", "Delete pattern") : zhEn("取消收藏", "Remove favorite");
        row.child(k.action(31, height, (w,h,over) -> {
            RtsIcons.draw(saved.isPattern() ? Icon.TRASH : Icon.HEART, w / 2d, h / 2d, 16, over ? p.trmDanger() : p.muted);
            if (over) k.tooltip(action);
        }, mouse -> {
            if (mouse != 0) return;
            ui.openContextMenu("remove_saved", host.pointerX(), host.pointerY(), name, List.of(
                    LiquidWidgets.MenuOption.item(zhEn("返回", "Back"), false, ui::closePopup),
                    new LiquidWidgets.MenuOption(action, saved.isNeiFavorite()
                            ? zhEn("也会从 NEI 收藏中移除", "Also removes the NEI favorite") : "",
                            Icon.TRASH, false, true, true, () -> remove(saved))));
        }));
        return row;
    }

    private void remove(NeiFavoriteRecipes.SavedRecipe saved) {
        if (!saved.remove()) {
            toast.accept(zhEn("配方已变化，请重新选择", "Recipe changed. Select again."));
            return;
        }
        if (target != null && saved.key.equals(target.canonicalKey()) && Objects.equals(pin, saved.recipePin())) clear();
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(saved.isPattern() ? zhEn("已删除样板", "Pattern deleted") : zhEn("已取消收藏", "Favorite removed"));
    }

    private void tip(CommanderWidgets k, CommanderBounds area) {
        k.paint(area, (w,h,over) -> {
            String hint = zhEn("按住 Alt，点 NEI 配方旁的 ＋ 导入，也可以从收藏中选择。",
                    "Hold Alt and click + beside an NEI recipe, or choose a favorite.");
            var font = RtsTrueTypeFont.regular(13);
            int top = 0;
            for (var line : font.wrap(hint, w, Math.min(4, h / 20))) {
                font.draw(line, 0, top, k.colors.muted);
                top += 20;
            }
        });
    }

    private void edit(CommanderWidgets k, CommanderBounds area) {
        k.surface(area);
        var b = area.inset(k.pad);
        if (target == null) {
            k.title(b.top(32), zhEn("新建样板", "New pattern"));
            tip(k, b.below(42));
            return;
        }
        var title = b.top(32);
        k.title(title.before(36), recipe == null ? target.displayName : recipe.primaryOutput.displayName);
        k.icon(title.right(32), Icon.CLOSE, zhEn("清空草稿", "Clear draft"), this::clear);
        var machine = b.below(36).top(30);
        k.button(machine, recipe == null ? zhEn("选择机器和配方", "Select recipe") : RtsI18n.machineName(recipe.machineId),
                Icon.CHEVRON_DOWN, Style.OUTLINE, zhEn("选择配方", "Select recipe"),
                () -> chooseRecipe(host.pointerX(), host.pointerY()));
        if (recipe == null) return;
        var actions = b.bottom(32);
        k.button(actions.cell(0, 2, 6), zhEn("保存样板", "Save pattern"), Icon.SAVE, Style.OUTLINE, null, () -> submit(false));
        k.button(actions.cell(1, 2, 6), zhEn("合成", "Craft"), Icon.PLUS, Style.PRIMARY, null, () -> submit(true));
        var space = b.above(38).below(71);
        if (recipe.inputs.stream().anyMatch(it -> it != null && it.alternatives.size() > 1)) {
            k.tabs(space.bottom(30), new String[]{zhEn("允许替代", "Allow substitutes"), zhEn("只用所选材料", "Exact materials")},
                    substitutes ? 0 : 1, i -> { substitutes = i == 0; pin = null; });
            space = space.above(34);
        }
        if (space.h() > 0) ingredients(k, space);
    }

    record IngredientGrid(int pitch, int columns, int rows) {
        static IngredientGrid fit(CommanderBounds b, boolean shaped, int count) {
            // Reserve two cells for the arrow and output, plus the scrollbar gutter.
            int room = b.w() - 9;
            int pitch = Math.min(Math.min(room / 5, b.h()),
                    Math.min(InventoryLayout.MAX_PITCH, Math.max(InventoryLayout.MIN_PITCH, b.h() / 3)));
            if (pitch < InventoryLayout.MIN_PITCH) return null;
            int columns = shaped ? 3 : Math.max(1, Math.min(count, room / pitch - 2));
            return new IngredientGrid(pitch, columns, Math.max(1, (count + columns - 1) / columns));
        }

        int width() { return pitch * columns + 9; }
    }

    private void ingredients(CommanderWidgets k, CommanderBounds b) {
        boolean shaped = recipe.isCraftingRecipe() && !recipe.craftingGrid.isEmpty();
        var cells = shaped ? recipe.craftingGrid : recipe.inputs;
        var layout = IngredientGrid.fit(b, shaped, cells.size());
        if (layout == null) return;
        int pitch = layout.pitch(), columns = layout.columns();
        int height = Math.min(b.h(), layout.rows() * pitch);
        int gridWidth = layout.width();
        int left = b.cx() - (gridWidth + 2 * pitch) / 2, top = b.cy() - height / 2;
        var grid = new Grid().pos(left, top).size(gridWidth, height).showScrollShadows(false);
        var scroll = new VerticalScrollData(false, 5);
        scroll.setScrollSpeed(pitch);
        grid.scrollable(scroll);
        for (int r = 0; r < layout.rows(); r++) {
            IWidget[] slots = new IWidget[shaped ? columns : Math.min(columns, cells.size() - r * columns)];
            for (int c = 0; c < slots.length; c++) {
                int i = r * columns + c;
                var spec = i < cells.size() ? cells.get(i) : null;
                int match = shaped ? inputFor(spec) : i;
                ItemKey item = spec == null ? null : choices.get(match);
                if (item == null && spec != null && !spec.alternatives.isEmpty()) item = spec.alternatives.get(0);
                boolean editable = match >= 0 && match < recipe.inputs.size() && spec != null
                        && recipe.inputs.get(match) != null && recipe.inputs.get(match).alternatives.size() > 1;
                String count = spec == null ? "" : spec.isProgrammedCircuit ? "#" + spec.circuitNumber
                        : spec.nonConsumed ? "◇" : spec.count > 1 || item != null && TerminalCatalog.fluid(item) ? TerminalCatalog.badge(item, spec.count) : "";
                String tip = spec == null ? null : item == null ? spec.label : item.displayName
                        + (spec.nonConsumed ? zhEn(" · 不消耗", " · Reusable") : " × " + OrderMaterials.amount(item, spec.count));
                if (editable) tip += zhEn(" · 点击选择材料", " · Select material");
                slots[c] = slot(k, item, pitch, count, tip, editable
                        ? () -> chooseMaterial(match, host.pointerX(), host.pointerY()) : null);
            }
            grid.row(slots);
        }
        k.root.child(grid);
        k.paint(new CommanderBounds(left + gridWidth, top, pitch, height),
                (w,h,over) -> center("→",0,0,w,h,18,k.colors.muted));
        var result = slot(k, recipe.primaryOutput, pitch, TerminalCatalog.badge(recipe.primaryOutput, recipe.primaryOutputCount),
                recipe.primaryOutput.displayName + " · " + PinnedRecipeSpec.buildSummaryHint(recipe), null);
        k.root.child(result.pos(left + gridWidth + pitch, b.cy() - pitch / 2));
    }

    private com.cleanroommc.modularui.widgets.ButtonWidget<?> slot(CommanderWidgets k, ItemKey item, int size,
                                                                 String amount, String hint, Runnable click) {
        var p = k.colors;
        var button = k.action(size, size, (w,h,over) -> {
            rect(1,1,w - 2,h - 2,4,over || click != null ? p.accent : p.border);
            rect(2,2,w - 4,h - 4,3,over ? p.hover : p.input);
            if (over && hint != null) k.tooltip(hint);
        }, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
        if (item != null) {
            var icon = display(item, ItemKeyAdapter.toStack(item), size - 4).pos(2, 2);
            if (!amount.isEmpty()) icon.overlay((ctx,x,y,w,h,theme) ->
                    SlotBadge.draw(amount, 0, 0, w, 0xFFFFFFFF));
            button.child(icon);
        } else if (!amount.isEmpty()) button.overlay((ctx,x,y,w,h,theme) ->
                center(amount, 2, 0, w - 4, h, 11, p.ink));
        return button;
    }

    private int inputFor(IngredientSpec cell) {
        if (cell == null) return -1;
        for (int i = 0; i < recipe.inputs.size(); i++) {
            var input = recipe.inputs.get(i);
            if (cell == input || input != null && input.nonConsumed == cell.nonConsumed
                    && input.alternatives.equals(cell.alternatives)) return i;
        }
        return -1;
    }
}
