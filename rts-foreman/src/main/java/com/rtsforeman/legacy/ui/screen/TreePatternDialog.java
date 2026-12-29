package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.RtsConfig;
import com.rtsforeman.legacy.api.ui.CraftingUiApi;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.nei.NeiFavoriteRecipes;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.PinnedRecipeSpec;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.production.recipe.RecipeStep;
import com.rtsforeman.legacy.production.recipe.RecipeTreeNode;
import com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer;
import com.rtsforeman.legacy.ui.glass.RtsIcons;
import com.rtsforeman.legacy.ui.glass.RtsTrueTypeFont;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/**
 * 配方树「生成样板」确认与逐项微调模态窗：
 * <ul>
 *   <li>最终成品（根节点）默认勾选「样板」；</li>
 *   <li>本单手选或已收藏的子配方默认保持「收藏」，支持逐行点亮 [❏] 升级为样板或点灭跳过；</li>
 *   <li>未修改的自动规划子配方默认折叠且全部不选，避免把临时兜底的冗余配方锁死进全局。</li>
 * </ul>
 */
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

    TreePatternDialog(LiquidWidgets ui, Consumer<String> toast, Function<ItemKey, ItemStack> icons) {
        this.ui = ui;
        this.toast = toast;
        this.icons = icons;
    }

    boolean isOpen() { return open; }

    void close() {
        open = false;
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
            toast.accept(zhEn("当前配方树没有可保存的工序", "No craftable recipes to save in this tree"));
            return;
        }
        for (Row row : collected.values()) {
            if (row.autoPlanned) autoRows.add(row);
            else primaryRows.add(row);
        }
        this.entry = order;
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
                    badge = hasPattern ? zhEn("成品 · 原样板", "Output · Pattern") : zhEn("成品", "Output");
                } else if (hasPattern) {
                    initial = SaveTarget.PATTERN;
                    badge = zhEn("原样板", "Pattern");
                } else if (hasRoutePin) {
                    initial = SaveTarget.FAVORITE;
                    badge = zhEn("本单手选", "Chosen");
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
        Map<ItemKey, String> patterns = new LinkedHashMap<>();
        Map<ItemKey, String> favorites = new LinkedHashMap<>();
        List<Row> all = new ArrayList<>(primaryRows.size() + autoRows.size());
        all.addAll(primaryRows);
        if (showAutoRows) all.addAll(autoRows);

        for (Row row : all) {
            if (row.target == SaveTarget.PATTERN) {
                patterns.put(row.item, row.pin);
            } else if (row.target == SaveTarget.FAVORITE) {
                // 如果某物品原本是样板但用户显式切回收藏，则移除原样板，让收藏生效。
                String existingPattern = queue.patternFor(row.item);
                if (existingPattern != null) queue.removePattern(row.item.canonicalKey(), existingPattern);
                favorites.put(row.item, row.pin);
            }
        }
        if (patterns.isEmpty() && favorites.isEmpty()) {
            toast.accept(zhEn("未选择需要保存的条目", "Nothing selected to save"));
            close();
            return;
        }
        if (!patterns.isEmpty()) queue.savePatterns(patterns);
        if (!favorites.isEmpty()) {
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

    void render(Minecraft mc, int vw, int vh, int mx, int my) {
        if (!open) return;
        ui.beginModalLayer();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        RtsTrueTypeFont fTitle = RtsTrueTypeFont.bold(15f);
        RtsTrueTypeFont fBold = RtsTrueTypeFont.bold(12f);
        RtsTrueTypeFont fReg = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont fSub = RtsTrueTypeFont.regular(10.5f);

        LiquidGlassRenderer.drawRoundedRect(0, 0, vw, vh, 0, RtsTheme.withAlpha(0xFF000000, pal.dark ? 0.56f : 0.34f));
        int mw = Math.min(540, vw - 40);
        int mh = Math.min(440, vh - 40);
        int mx0 = (vw - mw) / 2;
        int my0 = (vh - mh) / 2;
        // 点击遮罩关闭弹窗
        ui.addHit(0, 0, vw, vh, this::close);
        ui.addHit(mx0, my0, mw, mh, () -> {});

        int surf = pal.trmSurface();
        LiquidGlassRenderer.drawSdfPanel(mx0, my0, mw, mh, 14.0, surf, surf, pal.trmHairline(), 1.0f,
                pal.dark ? 0.65f : 0.25f, 30.0f, 10.0f, 0f, -1f);

        int px = mx0 + 16, pw = mw - 32;
        fTitle.draw(zhEn("保存配方树方案", "Save Recipe Tree"), px, my0 + 14, pal.ink);
        ui.icon(mx0 + mw - 40, my0 + 10, 28, RtsIcons.Icon.CLOSE, "text", zhEn("关闭", "Close"), mx, my, this::close);

        int barY = my0 + 46;
        fSub.draw(zhEn("成品默认存样板进终端，子配方默认存收藏（联动 NEI）",
                "Output defaults to Pattern; sub-recipes default to Favorite (synced to NEI)"), px, barY + 6, pal.muted);
        int btnW = 92;
        ui.drawIconTextButton(px + pw - btnW * 2 - 6, barY, btnW, 24, RtsIcons.Icon.HEART,
                zhEn("子配方全收藏", "Subs ♥"), "ghost", mx, my, () -> setAllSubTarget(SaveTarget.FAVORITE), null);
        ui.drawIconTextButton(px + pw - btnW, barY, btnW, 24, RtsIcons.Icon.COPY,
                zhEn("子配方全样板", "Subs ❏"), "ghost", mx, my, () -> setAllSubTarget(SaveTarget.PATTERN), null);

        List<Object> displayList = new ArrayList<>(primaryRows);
        if (!autoRows.isEmpty()) {
            displayList.add("AUTO_HEADER");
            if (showAutoRows) displayList.addAll(autoRows);
        }

        int listTop = barY + 32;
        int footerH = 74;
        int listH = Math.max(80, mh - (listTop - my0) - footerH);
        int rowH = 38;
        int visible = Math.max(1, listH / rowH);
        int offset = ui.registerScrollRegion("tree_pattern_rows", px, listTop, pw, visible * rowH, displayList.size(), visible);
        int rw = displayList.size() > visible ? pw - 10 : pw;

        int favCol = RecipeTreeCanvas.favoriteTint(pal);
        for (int i = offset; i < Math.min(displayList.size(), offset + visible); i++) {
            int ry = listTop + (i - offset) * rowH;
            Object itemObj = displayList.get(i);
            if ("AUTO_HEADER".equals(itemObj)) {
                boolean hov = mx >= px && mx < px + rw && my >= ry && my < ry + rowH - 4;
                ui.drawRow(px, ry, rw, rowH - 4, false, hov);
                String lbl = (showAutoRows ? "▾ " : "▸ ")
                        + zhEn("未修改的自动规划子配方（" + autoRows.size() + " 项，默认不锁定防冗余）",
                        "Unmodified auto-planned recipes (" + autoRows.size() + ", skipped by default)");
                fSub.draw(fSub.trim(lbl, rw - 16), px + 8, ry + 11, pal.muted);
                ui.addHit(px, ry, rw, rowH - 4, () -> showAutoRows = !showAutoRows);
                continue;
            }
            Row row = (Row) itemObj;
            boolean hov = mx >= px && mx < px + rw && my >= ry && my < ry + rowH - 4;
            ui.drawRow(px, ry, rw, rowH - 4, row.root, hov);
            ItemStack icon = icons.apply(row.item);
            if (icon != null) LiquidWidgets.drawItemStack(mc, mc.fontRenderer, icon, px + 6, ry + 5);
            int patBtnX = px + rw - 32;
            int favBtnX = patBtnX - 32;
            int textMax = Math.max(40, favBtnX - (px + 34) - 8);
            fBold.draw(fBold.trim(row.item.displayName, textMax), px + 34, ry + 4, pal.ink);
            fSub.draw(fSub.trim(row.originBadge + " · " + row.machineLabel, textMax), px + 34, ry + 19, pal.muted);

            boolean isFav = row.target == SaveTarget.FAVORITE;
            boolean isPat = row.target == SaveTarget.PATTERN;
            drawToggleIcon(favBtnX, ry + 4, 26, RtsIcons.Icon.HEART, isFav, favCol,
                    zhEn("设为收藏（不进终端，联动 NEI）", "Save as Favorite (sync NEI)"), mx, my,
                    () -> row.target = isFav ? SaveTarget.SKIP : SaveTarget.FAVORITE);
            drawToggleIcon(patBtnX, ry + 4, 26, RtsIcons.Icon.COPY, isPat, pal.trmOk(),
                    zhEn("设为样板（进入终端下单列表）", "Save as Pattern (appears in Terminal)"), mx, my,
                    () -> row.target = isPat ? SaveTarget.SKIP : SaveTarget.PATTERN);
        }
        ui.drawThinScrollBar(px + pw - 5, listTop, visible * rowH, offset, visible, displayList.size());

        int footY = my0 + mh - footerH + 6;
        LiquidGlassRenderer.drawRoundedRect(px, footY - 4, pw, 1.0, 0.5, pal.trmHairline());
        fReg.draw(zhEn("启动手选配方树时自动将成品存为样板", "Auto-save output as pattern on manual tree start"),
                px, footY + 4, pal.muted);
        ui.drawSwitch("tree_autosave_start", px + pw - 40, footY + 1, RtsConfig.autoSaveManualTreePatternOnStart, () -> {
            RtsConfig.autoSaveManualTreePatternOnStart = !RtsConfig.autoSaveManualTreePatternOnStart;
            RtsConfig.save();
        });

        int patCount = 0, favCount = 0;
        for (Row r : primaryRows) {
            if (r.target == SaveTarget.PATTERN) patCount++;
            else if (r.target == SaveTarget.FAVORITE) favCount++;
        }
        if (showAutoRows) {
            for (Row r : autoRows) {
                if (r.target == SaveTarget.PATTERN) patCount++;
                else if (r.target == SaveTarget.FAVORITE) favCount++;
            }
        }
        int btnY = my0 + mh - 40;
        int confirmW = 196;
        ui.drawIconTextButton(px + pw - confirmW - 86, btnY, 78, 30, null, zhEn("取消", "Cancel"),
                "ghost", mx, my, this::close, null);
        String saveLabel = zhEn("确认保存（" + patCount + " 样板 · " + favCount + " 收藏）",
                "Save (" + patCount + " pat · " + favCount + " fav)");
        ui.drawIconTextButton(px + pw - confirmW, btnY, confirmW, 30, RtsIcons.Icon.SAVE, saveLabel,
                (patCount + favCount) > 0 ? "primary" : "ghost", mx, my, this::confirm, null);
    }

    private void drawToggleIcon(int x, int y, int size, RtsIcons.Icon icon, boolean active, int activeColor,
                                String tip, int mx, int my, Runnable click) {
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        boolean hov = mx >= x && mx < x + size && my >= y && my < y + size;
        if (active) {
            LiquidGlassRenderer.drawRoundedRect(x, y, size, size, 6.0, RtsTheme.withAlpha(activeColor, 0.24f));
            LiquidGlassRenderer.drawRoundedOutline(x, y, size, size, 6.0, 1.0f, activeColor);
        } else if (hov) {
            LiquidGlassRenderer.drawRoundedRect(x, y, size, size, 6.0, pal.trmInkHover());
        }
        RtsIcons.draw(icon, x + size * 0.5, y + size * 0.5, 13.5, active ? activeColor : (hov ? pal.ink : pal.muted));
        if (hov) ui.deferTooltip(tip, "", mx, my);
        ui.addHit(x, y, size, size, click);
    }
}
