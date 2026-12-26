package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widget.scroll.VerticalScrollData;
import com.cleanroommc.modularui.widgets.layout.Grid;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.api.ui.InventoryQuery;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;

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
    private final VirtualGrid.Position libraryPosition = new VirtualGrid.Position();
    private SavedPattern editing;
    private int pitch = InventoryLayout.PREFERRED_PITCH;
    private List<SavedPattern> lastLibrary;
    private List<SavedPattern> filtered = List.of();
    private ItemKey target;
    private List<RecipeStep> recipes = List.of();
    private RecipeStep recipe;
    private String pin;
    private boolean substitutes;
    private long revision;
    private long browseRevision = -1;
    private final VirtualGrid.Position catalogPosition = new VirtualGrid.Position();
    private List<InGameRecipeSource.SearchEntry> sourceEntries;
    private List<ItemKey> catalog = List.of();
    private long catalogRevision;
    private boolean catalogOnly;
    private ItemKey hovered;
    private record View(List<SavedPattern> saved, String query, ItemKey target,
                        RecipeStep recipe, Map<Integer, ItemKey> choices, boolean substitutes, String pin,
                        SavedPattern editing, long catalogRevision, boolean catalogOnly, int pitch) {}
    private final Map<Integer, ItemKey> choices = new HashMap<>();

    PatternEditor(LiquidWidgets ui, Consumer<String> toast, LiquidCommanderScreen host) {
        this.ui = ui;
        this.toast = toast;
        this.host = host;
        search = ui.registerInput("pattern_search", "", zhEn("搜配方 / @模组", "Search recipes / @mod"), 96);
    }

    void load(ItemKey item, String requested) {
        if (item == null) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) {
            source.triggerAsyncWarmup();
            toast.accept(zhEn("正在读取配方，请稍后再选", "Recipes are loading"));
            return;
        }
        editing = null;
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
        toast.accept(zhEn("已存配方不可用，请重新选择", "Select a matching recipe"));
    }

    private void select(RecipeStep step, String imported) {
        browseRevision = -1;
        recipe = step;
        choices.clear();
        pin = imported;

        if (step == null) return;
        substitutes = imported == null || PinnedRecipeSpec.encodeIndexedChoice(step).equals(imported);
        RecipeStep focused = substitutes ? step : PinnedRecipeSpec.narrowStepToPinnedInputs(step, imported);
        for (int i = 0; i < focused.inputs.size(); i++) {
            var input = focused.inputs.get(i);
            if (input != null && !input.alternatives.isEmpty()) choices.put(i, input.displayAlternative());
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
        // 原样保留已匹配的 NEI / 旧样板。仅在手选材料后检查新编码是否锁定了每个槽位。
        if (!substitutes && pin == null) {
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
            toast.accept(zhEn("配方未保存，请检查配方", "Recipe could not be saved"));
            return;
        }
        browseRevision = -1;
        pin = selected;
        String key = target.canonicalKey();
        editing = SavedPattern.all().stream().filter(saved -> !saved.fromNei() && saved.preferred()
                && saved.key.equals(key) && selected.equals(saved.recipePin())).findFirst().orElse(null);
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已保存配方 · ", "Recipe saved · ") + recipe.primaryOutput.displayName);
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
                browseRevision = -1;
                choices.put(input, item);
                substitutes = false;
                pin = null;
            }));
        }
        if (!options.isEmpty()) ui.openContextMenu("editor_material", x, y, zhEn("指定材料", "Material"), options);
    }

    private void orderSaved(SavedPattern saved) {
        ItemKey key = ItemKey.fromCanonicalKey(saved.key);
        String chosen = saved.recipePin();
        if (key == null || chosen == null || chosen.isBlank() || live(saved) == null) {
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
        pitch = host.slotPitch();
        hovered = null;
        String query = search.value.trim();
        refreshCatalog(query);
        if (browseRevision >= 0 && browseRevision != ProductionQueue.get().manualPinsRevision()) {
            // 只刷新浏览时预填的做法。玩家已经手选的配方或材料仍属于本次编辑。
            showDefault(target);
        }
        var all = SavedPattern.all();
        if (all != lastLibrary || !query.equals(lastSearch)) {
            if (!query.equals(lastSearch)) libraryPosition.startAt(0);
            if (editing != null && all != lastLibrary) editing = live(editing);
            lastSearch = query;
            lastLibrary = all;
            var parsed = InventoryQuery.parse(query);
            filtered = query.isEmpty() ? all : all.stream().filter(saved -> {
                String name = displayName(saved);
                if (matches(query, name, saved.key, saved.description())) return true;
                var key = ItemKey.fromCanonicalKey(saved.key);
                return key != null && parsed.acceptsMod(key)
                        && parsed.matches(ItemKey.of(key.registryId, key.meta, name), true, 0);
            }).toList();
        }
        return new View(filtered, query, target, recipe, Map.copyOf(choices), substitutes, pin, editing, catalogRevision, catalogOnly, pitch);
    }

    private String displayName(SavedPattern saved) {
        if (saved.icon != null) return saved.icon.getDisplayName();
        var key = ItemKey.fromCanonicalKey(saved.key);
        return key == null ? zhEn("无法识别的物品", "Unknown item") : key.displayName;
    }

    boolean back() {
        if (target == null) return false;
        clear();
        return true;
    }

    private void clear() {
        target = null;
        editing = null;
        recipes = List.of();
        select(null, null);
    }

    void focusSearch() {
        ui.setFocusedInputId(search.id);
    }

    boolean key(int code) {
        if (hovered == null) return false;
        if (code == org.lwjgl.input.Keyboard.KEY_R) NeiBridge.openRecipesFor(hovered, ItemKeyAdapter.toStack(hovered));
        else if (code == org.lwjgl.input.Keyboard.KEY_U) NeiBridge.openUsagesFor(ItemKeyAdapter.toStack(hovered));
        else return false;
        return true;
    }

    private void refreshCatalog(String query) {
        var published = InGameRecipeSource.get().getSearchEntriesNonBlocking();
        if (published == sourceEntries && query.equals(lastSearch)) return;
        sourceEntries = published;
        catalogRevision++;
        if (query.isEmpty()) {
            // Use the published index directly. Only visible cells convert their keys to stacks.
            catalog = new AbstractList<>() {
                @Override public ItemKey get(int index) { return published.get(index).key; }
                @Override public int size() { return published.size(); }
            };
        } else {
            catalog = CraftingUiApi.get().searchItems(query, 100).stream()
                    .filter(hit -> hit.craftable).map(hit -> hit.key).toList();
        }
        if (!query.equals(lastSearch)) catalogPosition.startAt(0);
    }

    private void browse(ItemKey key) {
        if (key == null) return;
        var source = InGameRecipeSource.get();
        if (!source.isIndexed()) return;
        host.focusRecipe();
        showDefault(key);
    }

    private void showDefault(ItemKey key) {
        var source = InGameRecipeSource.get();
        var queue = ProductionQueue.get();
        String saved = ProductionQueue.lookupPinnedValue(queue.patterns(), key);
        if (saved != null) {
            load(key, saved);
            browseRevision = queue.manualPinsRevision();
            return;
        }
        target = key;
        editing = null;
        recipes = ProductionPlanner.diagnosticRecipeChoices(key, source);
        revision = source.getIndexRevision();
        // 只浏览物品不能算手选。在强制模式中，即使只剩一个做法也要明确选择。
        select(!queue.requiresPatterns() && recipes.size() == 1 ? recipes.get(0) : null, null);
        browseRevision = queue.manualPinsRevision();
    }

    void build(CommanderWidgets k, CommanderBounds area, boolean allowEditor) {
        if (area.h() < 18) return;
        if (target != null && allowEditor) {
            int wanted = editHeight(k, area);
            int minList = CraftingLayout.SEPARATION + pitch + CommanderBounds.TOOL_GAP;
            // Even a long machine recipe can scroll its ingredients independently of the library.
            int height = Math.min(wanted, area.h() >= minList + 208 ? area.h() - minList : area.h());
            edit(k, area.bottom(height));
            area = area.above(height + CommanderBounds.TOOL_GAP);
        }
        if (area.h() < 22) return;
        var bar = area.top(CraftingLayout.HEADER);
        boolean saved = !filtered.isEmpty() && !catalogOnly;
        String mine = zhEn("我的配方", "My recipes"), all = zhEn("全部配方", "All recipes");
        boolean compact = bar.w() < 355;
        int heading = compact ? Math.min(124, bar.w() / 2) : Math.min(216, bar.w() - 160);
        String[] labels = compact ? new String[]{zhEn("我的", "Mine"), zhEn("全部", "All")} : new String[]{mine, all};
        k.tabs(bar.left(heading), labels, new Icon[]{Icon.PATTERN, Icon.CRAFTING}, catalogOnly ? 1 : 0,
                index -> {
                    catalogOnly = index == 1;
                    if (!catalogOnly && filtered.isEmpty() && !lastLibrary.isEmpty()) resetSearch();
                });
        var field = bar.after(heading + CommanderBounds.TOOL_GAP).before(32);
        k.content(field, (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(search, x, y, w, h, Icon.SEARCH));
        boolean importing = host.isPatternEditor();
        k.button(bar.right(28), "", Icon.DOWNLOAD, importing ? Style.PRIMARY : Style.TEXT,
                importing ? zhEn("结束导入", "Finish importing") : zhEn("从 NEI 导入配方", "Import from NEI"),
                () -> host.openCraftingSubTab(importing ? "patterns" : "pinned"));
        var list = area.below(CraftingLayout.SEPARATION);
        if (list.h() < 1) return;
        if (!saved && !catalogOnly && list.h() >= 28 + pitch) {
            String tip = lastLibrary.isEmpty() ? zhEn("在下面选择配方保存，或在 NEI 收藏配方。", "Save a recipe below or favorite it in NEI.")
                    : zhEn("我的配方没有匹配项，以下是全部配方。", "No saved match. Showing all recipes.");
            k.paint(list.top(24), (w,h,over) -> {
                text(tip, 3,0,w - 6,h,11,k.colors.muted);
                if (over) k.tooltip(tip);
            });
            list = list.below(26);
        }
        if (saved) {
            int usable = Math.max(1, list.w() - InventoryLayout.SCROLLBAR);
            int rowW = usable / Math.max(1, usable / 174);
            int rowH = Math.min(Math.max(32, UiDensity.current().line), list.h());
            int height = CraftingLayout.savedHeight(list, filtered.size(), rowW, rowH);
            library(k, list.top(height), rowW, rowH);
            list = list.below(height + CommanderBounds.TOOL_GAP);
            if (catalog.isEmpty() || list.h() < pitch + CraftingLayout.SEPARATION) return;
            k.title(list.top(CraftingLayout.HEADER), all, Icon.CRAFTING);
            list = list.below(CraftingLayout.SEPARATION);
        }
        if (catalog.isEmpty()) {
            boolean empty = lastSearch.isEmpty();
            int top = Math.max(0, Math.min(78, list.h() - 62));
            k.illustration(list.top(top).above(6), empty ? com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_PATTERNS
                    : com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_SEARCH);
            String message = !empty ? zhEn("没有匹配的配方", "No matching recipes")
                    : InGameRecipeSource.get().hasSearchCatalog() ? zhEn("暂无配方", "No recipes")
                    : zhEn("正在读取配方…", "Loading recipes…");
            k.paint(list.below(top).top(24), (w,h,over) -> center(message, 0, 0, w, h, 12, k.colors.muted));
            if (!empty && list.h() >= 52)
                k.button(list.below(top + 24).top(28).inset(Math.max(0, list.w() - 120) / 2, 0),
                        zhEn("清空搜索", "Clear search"), Style.OUTLINE, this::resetSearch);
            return;
        }
        catalog(k, list);
    }

    private void resetSearch() {
        search.value = "";
        search.syncCaret();
    }

    private void catalog(CommanderWidgets k, CommanderBounds list) {
        var snapshot = sourceEntries;
        var shown = catalog;
        int inset = InventoryLayout.iconInset(pitch);
        k.root.child(VirtualGrid.items(k, list, shown, catalogPosition, pitch, pitch, pitch - 2 * inset, inset, inset,
                (icon, item) -> icon.show(item, ItemKeyAdapter::toStack), (item, w, h, over) -> {
                    inventorySlot(k.colors, 1, 1, w - 2, h - 2, over, item.equals(target) && editing == null);
                    if (over && !host.isModalOpen()) {
                        hovered = item;
                        k.tooltip(item.displayName);
                    }
                }, (item, mouse) -> {
                    if (!search.value.trim().equals(lastSearch) || shown != catalog
                            || snapshot != InGameRecipeSource.get().getSearchEntriesNonBlocking()) return;
                    if (mouse == 2 || mouse == 1 && net.minecraft.client.gui.GuiScreen.isShiftKeyDown())
                        host.openQuantityPicker(item, ItemKeyAdapter.toStack(item));
                    else if (mouse == 1) NeiBridge.openRecipesFor(item, ItemKeyAdapter.toStack(item));
                    else if (mouse == 0) browse(item);
                }));
    }

    private void library(CommanderWidgets k, CommanderBounds list, int width, int height) {
        var p = k.colors;
        int art = Math.min(pitch, Math.max(1, height - 6));
        k.root.child(VirtualGrid.items(k, list, filtered, libraryPosition, width, height, art, 5, (height - art) / 2,
                (icon, saved) -> {
                    var item = ItemKey.fromCanonicalKey(saved.key);
                    if (item == null) icon.showDevice(saved.icon);
                    else icon.show(item, key -> saved.icon == null ? ItemKeyAdapter.toStack(key) : saved.icon);
                }, (saved, w, h, over) -> {
                    boolean selected = saved == editing;
                    tileBackground(p, 1, 1, w - 2, h - 2, over, selected);
                    int left = art + 11;
                    String source = saved.source() + (saved.preferred() ? zhEn(" · 默认", " · Default") : "");
                    int ink = saved.fromNei() ? p.accent : p.muted;
                    if (h >= 31) {
                        strong(displayName(saved),left,1,w - left - 5,h/2,12,p.ink);
                        text(source,left,h/2,w - left - 5,h/2 - 1,11,ink);
                    } else text(displayName(saved),left,0,w - left - 5,h,12,p.ink);
                    if (over && !host.isModalOpen()) {
                        hovered = ItemKey.fromCanonicalKey(saved.key);
                        k.tooltip(displayName(saved) + "\n" + saved.description());
                    }
                }, (saved, mouse) -> {
                    if (!search.value.trim().equals(lastSearch) || lastLibrary != SavedPattern.all()
                            || !filtered.contains(saved)) return;
                    if (mouse == 2 || mouse == 1 && net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) orderSaved(saved);
                    else if (mouse == 1 && saved.icon != null) NeiBridge.openRecipesFor(saved.icon);
                    else if (mouse == 0) {
                        var key = ItemKey.fromCanonicalKey(saved.key);
                        if (key == null) {
                            confirmRemove(saved);
                            return;
                        }
                        host.focusRecipe();
                        load(key, saved.recipePin());
                        if (key.equals(target)) editing = saved;
                    }
                }));
    }

    private static SavedPattern live(SavedPattern saved) {
        for (var current : SavedPattern.all()) {
            if (current.key.equals(saved.key) && current.fromNei() == saved.fromNei()
                    && Objects.equals(current.recipePin(), saved.recipePin())) return current;
        }
        return null;
    }

    private void confirmRemove(SavedPattern saved) {
        host.confirm(SavedPattern.deletion(displayName(saved), saved.fromNei(), () -> remove(saved)));
    }

    private void remove(SavedPattern saved) {
        if (live(saved) == null || !saved.remove()) {
            toast.accept(zhEn("配方已变化，请重新选择", "Recipe changed. Select again."));
            return;
        }
        if (editing == saved || target != null && saved.key.equals(target.canonicalKey()) && Objects.equals(pin, saved.recipePin())) clear();
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已删除配方", "Saved recipe deleted"));
    }

    private int editHeight(CommanderWidgets k, CommanderBounds area) {
        // Keep recipe, ingredients and actions together even in a tall window.
        boolean alternates = recipe != null && recipe.inputs.stream().anyMatch(it -> it != null && it.alternatives.size() > 1);
        boolean shaped = recipe != null && recipe.isCraftingRecipe() && !recipe.craftingGrid.isEmpty();
        var layout = recipe == null ? null : IngredientGrid.fit(area.inset(k.pad), shaped,
                shaped ? recipe.craftingGrid.size() : recipe.inputs.size(), pitch);
        int height = layout == null ? 72 : 109 + (alternates ? 34 : 0) + layout.rows() * layout.pitch() + 16;
        return height + 2 * k.pad;
    }

    private void edit(CommanderWidgets k, CommanderBounds panel) {
        boolean alternates = recipe != null && recipe.inputs.stream().anyMatch(it -> it != null && it.alternatives.size() > 1);
        k.surface(panel);
        var b = panel.inset(k.pad);
        var title = b.top(32);
        var saved = editing;
        var name = title.before(saved == null ? 36 : 68);
        String text = recipe == null ? target.displayName : recipe.primaryOutput.displayName;
        k.hit(name, (w,h,over) -> {
            strong(text, 0,0,w,h,13,k.colors.ink);
            if (over) k.tooltip(text);
        }, null);
        if (saved != null) k.icon(title.right(64).left(30), Icon.TRASH,
                zhEn("删除已存配方", "Delete saved recipe"), () -> confirmRemove(saved));
        k.icon(title.right(30), Icon.CLOSE,
                zhEn("收起配方详情", "Close recipe details"), this::clear);
        var machine = b.below(36).top(30);
        k.button(machine, recipe == null ? zhEn("选择机器和配方", "Select recipe") : RtsI18n.machineName(recipe.machineId),
                Icon.CHEVRON_DOWN, Style.OUTLINE, zhEn("选择配方", "Select recipe"),
                () -> chooseRecipe(host.pointerX(), host.pointerY()));
        if (recipe == null) return;
        var actions = b.bottom(32);
        k.button(actions.cell(0, 2, 6), zhEn("保存配方", "Save recipe"), Icon.SAVE, Style.OUTLINE, null, () -> submit(false));
        k.button(actions.cell(1, 2, 6), zhEn("合成", "Craft"), Icon.PLUS, Style.PRIMARY, null, () -> submit(true));
        var space = b.above(38).below(71);
        if (alternates) {
            k.tabs(space.bottom(30), new String[]{zhEn("允许替代", "Allow substitutes"), zhEn("只用所选材料", "Exact materials")},
                    substitutes ? 0 : 1, i -> { browseRevision = -1; substitutes = i == 0; pin = null; });
            space = space.above(34);
        }
        if (space.h() > 0) ingredients(k, space);
    }

    record IngredientGrid(int pitch, int columns, int rows) {
        static IngredientGrid fit(CommanderBounds b, boolean shaped, int count, int preferred) {
            // Reserve two cells for the arrow and output, plus the scrollbar gutter.
            int room = b.w() - 9;
            int pitch = Math.min(Math.min(room / 5, b.h()),
                    Math.min(preferred, Math.max(18, b.h() / 3)));
            if (pitch < 18) return null;
            int columns = shaped ? 3 : Math.max(1, Math.min(count, room / pitch - 2));
            return new IngredientGrid(pitch, columns, Math.max(1, (count + columns - 1) / columns));
        }

        int width() { return pitch * columns + 9; }
    }

    private void ingredients(CommanderWidgets k, CommanderBounds b) {
        boolean shaped = recipe.isCraftingRecipe() && !recipe.craftingGrid.isEmpty();
        var cells = shaped ? recipe.craftingGrid : recipe.inputs;
        var layout = IngredientGrid.fit(b, shaped, cells.size(), pitch);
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
                if (item == null && spec != null) item = spec.displayAlternative();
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
            inventorySlot(p, 1, 1, w - 2, h - 2, over, click != null);
            if (over && hint != null) k.tooltip(hint);
        }, click == null ? null : mouse -> { if (mouse == 0) click.run(); });
        if (item != null) {
            int inset = InventoryLayout.iconInset(size);
            var icon = display(item, ItemKeyAdapter.toStack(item), size - 2 * inset).pos(inset, inset);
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
