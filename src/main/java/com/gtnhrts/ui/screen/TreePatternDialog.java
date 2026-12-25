package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Save selected recipes without adding a task or changing stock. */
final class TreePatternDialog {
    enum SaveTarget { FAVORITE, PATTERN, SKIP }

    static final class Row {
        final ItemKey item;
        final String pin;
        final String machineLabel;
        final boolean root;
        final boolean autoPlanned;
        final String originBadge;
        SaveTarget target;

        Row(ItemKey item, String pin, String machineLabel, boolean root, boolean autoPlanned,
            String originBadge, SaveTarget initial) {
            this.item = item;
            this.pin = pin;
            this.machineLabel = machineLabel;
            this.root = root;
            this.autoPlanned = autoPlanned;
            this.originBadge = originBadge;
            this.target = initial;
        }
    }

    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Function<ItemKey, ItemStack> icons;
    private boolean open;
    private ProductionQueue.QueueEntry entry;
    private Runnable onSaved;
    private final List<Row> primaryRows = new ArrayList<>();
    private final List<Row> autoRows = new ArrayList<>();
    private boolean showAutoRows;
    private final CommanderWindow window = new CommanderWindow();
    private CommanderBounds bounds;
    private record View(boolean expanded, int patterns, int favorites, int replaced, boolean automatic) {}
    private long pinsRevision;
    private int replacements;

    TreePatternDialog(LiquidWidgets ui, Consumer<String> toast, Function<ItemKey, ItemStack> icons) {
        this.ui = ui;
        this.toast = toast;
        this.icons = icons;
    }

    boolean isOpen() { return open; }

    void close() {
        open = false;
        bounds = null;
        window.invalidate();
        entry = null;
        onSaved = null;
        primaryRows.clear();
        autoRows.clear();
        showAutoRows = false;
    }

    void open(ProductionQueue.QueueEntry order, ProductionPlan plan, Runnable onSaved) {
        close();
        if (order == null || plan == null || plan.rootTree == null) return;
        ProductionQueue queue = ProductionQueue.get();
        Map<String, String> effectivePins = queue.getEffectivePinnedRecipes(order);
        Map<String, Row> collected = new LinkedHashMap<>();
        collectTree(plan.rootTree, true, order, queue, effectivePins, collected);
        if (collected.isEmpty()) {
            toast.accept(zhEn("没有可以保存的配方", "No craftable recipes to save in this tree"));
            return;
        }
        for (Row row : collected.values()) {
            if (row.autoPlanned) autoRows.add(row);
            else primaryRows.add(row);
        }
        this.entry = order;
        this.pinsRevision = queue.manualPinsRevision();
        this.onSaved = onSaved;
        this.open = true;
        this.showAutoRows = false;
        ui.setScrollOffset("tree_pattern_rows", 0);
    }

    private static void collectTree(RecipeTreeNode node, boolean isRoot, ProductionQueue.QueueEntry order,
                                    ProductionQueue queue, Map<String, String> effectivePins,
                                    Map<String, Row> out) {
        if (node == null || node.item == null) return;
        ItemKey item = isRoot && order.target != null ? order.target : node.item;
        String key = item.canonicalKey();
        if (node.recipe != null && !out.containsKey(key)) {
            String selected = ProductionQueue.lookupPinnedValue(effectivePins, item);
            String pin = PinnedRecipeSpec.matchesExactRecipe(node.recipe, selected)
                    ? selected : PinnedRecipeSpec.encodeIndexedChoice(node.recipe);
            if (!PinnedRecipeSpec.recipeIdentityOf(pin).isEmpty()
                    && !queue.disabledRecipes().entries().containsKey(PinnedRecipeSpec.recipeIdentityOf(pin))) {
                boolean hasRoutePin = order.hasRoutePin(item) || (isRoot && order.getPinnedRecipeOverride() != null);
                boolean hasPattern = queue.patternFor(item) != null;
                boolean hasFavorite = queue.favoriteFor(item) != null;
                boolean autoPlanned = !isRoot && !hasRoutePin && !hasPattern && !hasFavorite;
                SaveTarget initial;
                String badge;
                if (isRoot) {
                    initial = SaveTarget.PATTERN;
                    badge = hasPattern ? zhEn("成品 · 已保存的样板", "Output · Pattern") : zhEn("成品", "Output");
                } else if (hasPattern) {
                    initial = SaveTarget.PATTERN;
                    badge = zhEn("已保存的样板", "Pattern");
                } else if (hasRoutePin) {
                    initial = SaveTarget.FAVORITE;
                    badge = zhEn("手动选择", "Chosen");
                } else if (hasFavorite) {
                    initial = SaveTarget.FAVORITE;
                    badge = zhEn("已收藏", "Favorite");
                } else {
                    initial = SaveTarget.SKIP;
                    badge = zhEn("自动规划", "Auto");
                }
                String machine = RtsI18n.machineName(node.recipe.machineId);
                out.put(key, new Row(item, pin, machine, isRoot, autoPlanned, badge, initial));
            }
        }
        for (RecipeTreeNode child : node.children) {
            collectTree(child, false, order, queue, effectivePins, out);
        }
    }

    boolean handleKeyTyped(int keyCode) {
        if (!open) return false;
        if (keyCode == Keyboard.KEY_ESCAPE) {
            close();
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            confirm();
            return true;
        }
        return true;
    }

    private void setAllSubTarget(SaveTarget target) {
        for (Row row : primaryRows) {
            if (!row.root) row.target = target;
        }
        if (showAutoRows) {
            for (Row row : autoRows) row.target = target;
        }
    }

    private void confirm() {
        if (!open || entry == null) return;
        ProductionQueue queue = ProductionQueue.get();
        if (queue.manualPinsRevision() != pinsRevision || queue.findByEntryId(entry.entryId) != entry
                && queue.getLastDiagnosticEntry() != entry) {
            toast.accept(zhEn("任务或配方有变化，请重新选择", "Task or recipes changed. Select again."));
            close();
            return;
        }
        Map<ItemKey, String> patterns = new LinkedHashMap<>();
        Map<ItemKey, String> favorites = new LinkedHashMap<>();
        List<Row> all = new ArrayList<>(primaryRows.size() + autoRows.size());
        all.addAll(primaryRows);
        all.addAll(autoRows);

        for (Row row : all) {
            if (row.target == SaveTarget.PATTERN) {
                patterns.put(row.item, row.pin);
            } else if (row.target == SaveTarget.FAVORITE) {
                favorites.put(row.item, row.pin);
            }
        }
        if (patterns.isEmpty() && favorites.isEmpty()) {
            toast.accept(zhEn("请先选择要保存的配方", "Choose a recipe to save"));
            return;
        }
        if (!patterns.isEmpty() && !queue.savePatterns(patterns)) {
            toast.accept(zhEn("保存样板失败，请检查存档", "Could not save patterns. Check the world save."));
            return;
        }
        if (!favorites.isEmpty()) {
            for (var item : favorites.keySet()) {
                String previous = queue.patternFor(item);
                if (previous != null && !queue.removePattern(item.canonicalKey(), previous)) {
                    toast.accept(zhEn("无法将样板改为收藏，请重新检查", "Could not convert a pattern to a favorite."));
                    close();
                    CraftingUiApi.get().requestQueuePreview();
                    return;
                }
            }
            queue.saveFavorites(favorites);
            for (Map.Entry<ItemKey, String> fav : favorites.entrySet()) {
                NeiFavoriteRecipes.syncFavoriteToNei(fav.getKey(), fav.getValue());
            }
        }
        for (ItemKey item : patterns.keySet()) {
            entry.setRoutePin(item, null);
            if (item.equals(entry.target)) entry.setPinnedRecipeOverride(null);
        }
        for (ItemKey item : favorites.keySet()) {
            entry.setRoutePin(item, null);
            if (item.equals(entry.target)) entry.setPinnedRecipeOverride(null);
        }
        Runnable callback = onSaved;
        close();
        if (callback != null) callback.run();
        CraftingUiApi.get().requestQueuePreview();
        toast.accept(zhEn("已保存 ", "Saved ") + patterns.size() + zhEn(" 个样板 · ", " patterns · ")
                + favorites.size() + zhEn(" 个收藏", " favorites"));
    }

    void dispose() {
        close();
        window.release();
    }

    void tick() { if (open) window.tick(); }
    void drag(int x, int y, int button, long time) { window.drag(x, y, button, time); }
    void scroll(int x, int y, int wheel) { window.wheel(x, y, wheel); }
    boolean release(int x, int y, int button) { return window.up(x, y, button); }
    void click(int x, int y, int button) {
        if (!window.press(x, y, button) && button == 0) close();
    }

    int[] avoidRect(int width, int height) {
        return bounds == null ? null : bounds.toMcGui(width, height);
    }

    void render(Minecraft mc, int vw, int vh, int mx, int my) {
        if (!open) { window.release(); return; }
        ui.beginModalLayer();
        int w = Math.min(565, vw - 24), h = Math.min(455, vh - 24);
        bounds = new CommanderBounds((vw - w) / 2, (vh - h) / 2, w, h);
        LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, RtsTheme.withAlpha(0xFF0A0E14, 0.4f));
        int patterns = 0, favorites = 0;
        replacements = 0;
        for (var rows : List.of(primaryRows, autoRows)) {
            for (var row : rows) {
                if (row.target == SaveTarget.PATTERN) patterns++;
                else if (row.target == SaveTarget.FAVORITE) {
                    favorites++;
                    if (ProductionQueue.get().patternFor(row.item) != null) replacements++;
                }
            }
        }
        var state = new View(showAutoRows, patterns, favorites, replacements, RtsConfig.autoSaveManualTreePatternOnStart);
        window.render(mc.currentScreen, ui, bounds, state, mx, my, 0, k -> build(k, state));
    }

    private void build(CommanderWidgets k, View state) {
        var p = k.colors;
        var top = k.header.inset(k.pad,0);
        k.title(top.before(36), zhEn("保存配方", "Save recipes"));
        k.icon(top.right(30), Icon.CLOSE, zhEn("关闭", "Close"), this::close);
        var body = k.body;
        if (primaryRows.size() > 1 || showAutoRows && !autoRows.isEmpty()) {
            var tools = body.top(30);
            k.button(tools.cell(0, 2, 5), zhEn("收藏材料配方", "Favorite inputs"), Icon.HEART,
                    Style.TEXT, zhEn("收藏列表中的材料配方，并同步到 NEI", "Favorite visible input recipes and sync to NEI"),
                    () -> setAllSubTarget(SaveTarget.FAVORITE));
            k.button(tools.cell(1, 2, 5), zhEn("材料存为样板", "Save input patterns"), Icon.COPY, Style.TEXT,
                    zhEn("把列表中的材料配方存为样板", "Save visible input recipes as patterns"),
                    () -> setAllSubTarget(SaveTarget.PATTERN));
            body = body.below(33);
        }
        var actions = body.bottom(34);
        var option = body.above(38).bottom(30);
        var list = body.above(72);
        if (replacements > 0) {
            k.paint(list.bottom(25), (w,h,over) -> text(zhEn("将把 " + replacements + " 个样板改为收藏",
                    replacements + " patterns will become favorites"), 0,0,w,h,12,p.trmWarn()));
            list = list.above(26);
        }
        var rows = new ArrayList<>(primaryRows);
        if (!autoRows.isEmpty()) {
            rows.add(null);
            if (showAutoRows) rows.addAll(autoRows);
        }
        int width = list.w() - 9;
        k.list("tree_pattern_rows", list, rows.size(), index -> {
            var row = rows.get(index);
            if (row != null) return option(k, row, width);
            return k.action(width, 36, (w,h,over) -> {
                String label = (showAutoRows ? zhEn("收起", "Hide") : zhEn("展开", "Show"))
                        + zhEn("自动选择的配方", " automatic recipes") + " (" + autoRows.size() + ")";
                center(label, 0,0,w,h,12,p.accent);
            }, mouse -> { if (mouse == 0) showAutoRows = !showAutoRows; });
        });
        k.hit(option, (w,h,over) -> {
            if (over) rect(0,0,w,h,4,p.hover);
            rect(4,h / 2 - 8,16,16,3,state.automatic ? p.accent : p.border);
            if (state.automatic) RtsIcons.draw(Icon.CHECK,12,h / 2d,12,p.onAccent());
            text(zhEn("开始合成时，自动保存手动选择的成品配方", "Save manually chosen output recipes on start"),
                    26,0,w - 30,h,12,p.ink);
        }, button -> {
            if (button != 0) return;
            RtsConfig.autoSaveManualTreePatternOnStart = !state.automatic;
            RtsConfig.save();
        });
        int count = state.patterns + state.favorites;
        String label = zhEn("保存 " + count + " 项", "Save " + count);
        String tip = zhEn("样板 " + state.patterns + " · 收藏 " + state.favorites,
                state.patterns + " patterns · " + state.favorites + " favorites");
        k.button(actions.cell(0,2,6), zhEn("取消", "Cancel"), Style.TEXT, this::close);
        k.button(actions.cell(1,2,6), label, Icon.SAVE, Style.PRIMARY, tip, count > 0 ? this::confirm : null);
    }

    private IWidget option(CommanderWidgets k, Row row, int w) {
        var p = k.colors;
        int h = 42;
        int choice = Math.min(68, Math.max(44, w / 6));
        var flow = Flow.row().size(w,h);
        var name = k.action(w - choice * 2,h,(width,height,over) -> {
            strong(row.item.displayName,39,1,width - 41,21,13,p.ink);
            String detail = row.originBadge + " · " + row.machineLabel;
            text(detail,39,21,width - 41,18,11,p.muted);
            if (over) k.tooltip(row.item.displayName + " · " + detail);
        },null);
        flow.child(name.child(display(row.item, icons.apply(row.item), 30).pos(3,6)));
        for (var target : List.of(SaveTarget.FAVORITE, SaveTarget.PATTERN)) {
            boolean favorite = target == SaveTarget.FAVORITE;
            flow.child(k.action(choice,h,(width,height,over) -> {
                boolean picked = row.target == target;
                if (picked || over) rect(2,6,width - 4,height - 12,5,picked ? p.trmAccentSoft() : p.hover);
                center(favorite ? zhEn("收藏", "Favorite") : zhEn("样板", "Pattern"),0,0,width,height,12,
                        picked ? p.accent : p.muted);
                if (over) k.tooltip(picked ? zhEn("取消选择", "Deselect") : favorite
                        ? zhEn("加入收藏，并同步到 NEI", "Favorite and sync to NEI")
                        : zhEn("存为样板，可在库存里合成", "Save a pattern for crafting from inventory"));
            }, mouse -> {
                if (mouse == 0) row.target = row.target == target ? SaveTarget.SKIP : target;
            }));
        }
        return flow;
    }
}
