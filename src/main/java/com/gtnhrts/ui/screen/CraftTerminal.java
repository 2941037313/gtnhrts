package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.*;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.item.ItemStack;
import org.lwjgl.input.Keyboard;

import java.util.*;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.TerminalCatalog.*;

/** 仅管理界面。取放仍通过玩家走位和真实容器，预览不占生产队列。 */
final class CraftTerminal {
    private final LiquidCommanderScreen host;
    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Map<ItemKey, ItemStack> icons = new HashMap<>();
    private final Map<String, ItemKey> patterns = new LinkedHashMap<>();
    private final PatternEditor editor;
    private Map<ItemKey, Integer> stock = Map.of();
    private List<Row> rows = List.of();
    private List<ItemKey> matches = List.of();
    private String query;
    private long refreshAt, indexRevision, pinRevision = -1;
    private boolean catalogReady;
    private Filter filter = preference(RtsConfig.terminalFilter, Filter.ALL);
    private Sort sort = preference(RtsConfig.terminalSort, Sort.COUNT);
    private ItemKey hovered;
    private TerminalInventoryGrid inventoryGrid;
    private int pickupIndex = -1;
    private long lastClick;
    private TerminalReview review;

    CraftTerminal(LiquidCommanderScreen host, LiquidWidgets ui, Consumer<String> toast) {
        this.host = host;
        this.ui = ui;
        this.toast = toast;
        editor = new PatternEditor(ui, toast, host);
    }

    void invalidate() {
        query = null;
        refreshAt = 0;
        icons.clear();
    }

    void review(ItemKey key, int count) {
        cancelReview();
        review = new TerminalReview(key, count);
        ui.setScrollOffset("terminal_bill", 0);
    }

    boolean cancelReview() {
        if (review == null) return false;
        review.cancel();
        review = null;
        return true;
    }

    void importPattern(ItemKey item, String pin) {
        host.openCraftingSubTab("pinned");
        editor.load(item, pin);
    }

    void renderPatterns(int x, int y, int w, int h, int mx, int my) {
        editor.draw(x, y, w, h, mx, my);
    }

    private ItemStack icon(ItemKey key) {
        return icons.computeIfAbsent(key, ItemKeyAdapter::toStack);
    }

    private void refresh(String text) {
        var queue = ProductionQueue.get();
        var source = InGameRecipeSource.get();
        long now = System.currentTimeMillis();
        // 配方索引与搜索目录分两步发布，预热期间输入的关键词也要在目录就绪后自动补查。
        boolean ready = text.isEmpty() || source.hasSearchCatalog();
        boolean changed = !text.equals(query) || source.getIndexRevision() != indexRevision || ready != catalogReady;
        if (!changed && queue.manualPinsRevision() == pinRevision && now < refreshAt) return;
        if (changed) {
            query = text;
            catalogReady = ready;
            indexRevision = source.getIndexRevision();
            ui.setScrollOffset("terminal_grid", 0);
            matches = text.isEmpty() ? List.of() : CraftingUiApi.get().searchItems(text, 100)
                    .stream().filter(result -> result.craftable).map(result -> result.key).toList();
        }
        if (pinRevision != queue.manualPinsRevision() || changed) {
            pinRevision = queue.manualPinsRevision();
            patterns.clear();
            for (var saved : NeiFavoriteRecipes.savedRecipes()) {
                if (!saved.isPattern()) continue;
                ItemKey key = ItemKey.fromCanonicalKey(saved.key);
                if (key == null) continue;
                if (saved.icon != null) key = ItemKey.of(key.registryId, key.meta, saved.icon.getDisplayName());
                patterns.put(saved.key, key);
            }
        }
        if (now >= refreshAt) {
            stock = StationRegistry.get().terminalStock();
            refreshAt = now + 800;
        }
        rows = TerminalCatalog.rows(stock, patterns, matches, text, filter, sort);
        if (icons.size() > 768) icons.clear();
    }

    boolean key(int code) {
        if (hovered == null || review != null || ui.isPopupOpen() || ui.hasFocusedInput()) return false;
        if (code == Keyboard.KEY_R) NeiBridge.openRecipesFor(hovered, icon(hovered));
        else if (code == Keyboard.KEY_U) NeiBridge.openUsagesFor(icon(hovered));
        else return false;
        return true;
    }

    void clickSearch() {
        long now = System.currentTimeMillis();
        if (now - lastClick < 300) {
            host.clearTerminalSearch();
            lastClick = 0;
        } else lastClick = now;
    }

    void draw(LiquidWidgets.TextInput input, int x, int y, int w, int h, int mx, int my) {
        hovered = null;
        inventoryGrid = null;
        if (review != null) {
            TerminalReview draft = review;
            draft.draw(ui, host, x, y, w, h, mx, my, this::cancelReview, () -> {
                if (review == draft) showTree(draft.key, draft.count);
            }, () -> {
                if (review != draft) return;
                // 确认的数量只属于本次预览，不与队列里的同名物品合并。
                cancelReview();
                ProductionQueue queue = ProductionQueue.get();
                queue.clearLastDiagnosticPlan();
                int index = queue.addNewEntryWithPinnedRecipe(draft.key, icon(draft.key), draft.count, null);
                toast.accept(CraftingUiApi.get().startQueueEntry(index).message);
            });
            return;
        }
        var pal = RtsTheme.resolvedPalette();
        int side = w >= 566 ? Math.min(256, w / 3) : 0;
        int gridW = side == 0 ? w : w - side - 16;
        if (side > 0) {
            int sx = x + w - side;
            ui.drawIconTextButton(sx, y, side, 30, RtsIcons.Icon.LIST, zhEn("生产队列", "Queue"), "ghost",
                    mx, my, () -> host.openCraftingSubTab("queue"), null);
            host.renderTerminalQueue(sx, y + 38, side, h - 38, mx, my);
        }
        int right = x + gridW;
        ui.drawTextInputWithIcon(input, x, y, gridW - 108, 30, RtsIcons.Icon.SEARCH);
        String[] filters = {zhEn("全部", "All"), zhEn("有库存", "In stock"), zhEn("有样板", "Patterns"), zhEn("流体", "Fluids")};
        String[] sorts = {zhEn("数量", "Count"), zhEn("名称", "Name"), zhEn("模组", "Mod")};
        ui.icon(right - 102, y, 30, RtsIcons.Icon.FILTER, filter == Filter.ALL ? "text" : "on",
                zhEn("筛选 · ", "Filter · ") + filters[filter.ordinal()], mx, my,
                () -> choose(filters, filter.ordinal(), right - 102, y + 32, i -> filter = Filter.values()[i]));
        ui.icon(right - 66, y, 30, RtsIcons.Icon.LIST, sort == Sort.COUNT ? "text" : "on",
                zhEn("排序 · ", "Sort · ") + sorts[sort.ordinal()], mx, my,
                () -> choose(sorts, sort.ordinal(), right - 66, y + 32, i -> sort = Sort.values()[i]));
        ui.icon(right - 30, y, 30, RtsIcons.Icon.REFRESH, "text", zhEn("巡查仓库", "Scan storage"),
                mx, my, () -> { if (!busy()) toast.accept(CraftingUiApi.get().startStorageIndex(true).message); });
        refresh(input.value.trim());
        int top = y + 38;
        int slot = Math.min(37, Math.min(gridW / 9, (h - 110) / 4));
        int invH = slot >= 28 ? slot * 4 + 28 : 0;
        int gridH = h - 38 - invH;
        Grid grid = Grid.fit(gridW, gridH);
        int total = grid.rows(rows.size());
        int start = ui.registerScrollRegion("terminal_grid", x, top, gridW, gridH, total, grid.visible());
        int pitch = grid.pitch();
        for (int row = 0; row < grid.visible(); row++) {
            for (int col = 0; col < grid.columns(); col++) {
                int idx = (row + start) * grid.columns() + col;
                int sx = x + col * pitch, sy = top + row * pitch;
                if (idx >= rows.size()) {
                    slot(sx, sy, pitch, mx, my, null, "", false);
                    continue;
                }
                Row entry = rows.get(idx);
                ItemKey key = entry.key();
                String amount = entry.count() > 0 ? compact(entry.count()) : entry.pattern() ? zhEn("合成", "Craft") : zhEn("配方", "Plan");
                boolean hover = slot(sx, sy, pitch, mx, my, icon(key), amount, entry.pattern());
                if (hover) {
                    hovered = key;
                    String label = key.displayName + "  " + entry.count() + (fluid(key) ? " mB" : "")
                            + (entry.pattern() ? zhEn(" · 样板", " · Pattern") : "");
                    ui.deferTooltip(label, entry.count() > 0
                            ? zhEn("左取一组 · 右取一份 · 中键合成 · R/U 配方/用途", "Left stack · Right one · Middle craft · R/U recipes/uses")
                            : zhEn("点击合成 · R 配方 · U 用途", "Click to craft · R recipes · U uses"), mx, my);
                }
                ui.addHit(sx, sy, pitch - 2, pitch - 2, () -> activate(entry, false), () -> activate(entry, true),
                        () -> host.openQuantityPicker(key, icon(key)));
            }
        }
        ui.drawThinScrollBar(right - 5, top, gridH, start, grid.visible(), total);
        if (rows.isEmpty()) {
            var font = RtsTrueTypeFont.regular(12);
            String message = !catalogReady ? zhEn("正在读取配方…", "Loading recipes…")
                    : filter != Filter.ALL ? zhEn("此筛选下没有物品", "No matches for this filter")
                    : query.isEmpty() ? zhEn("搜索配方或点刷新巡查箱子", "Search recipes or scan storage") : zhEn("未找到物品", "No matches");
            font.drawCentered(message, x + gridW / 2, top + gridH / 2 - 8, pal.muted);
        }
        if (invH > 0) inventory(x + (gridW - slot * 9) / 2, y + h - invH, slot, mx, my);
    }

    private void choose(String[] labels, int selected, int x, int y, Consumer<Integer> set) {
        List<LiquidWidgets.MenuOption> items = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            items.add(LiquidWidgets.MenuOption.item(labels[i], i == selected, () -> {
                set.accept(index);
                if (index != selected) {
                    RtsConfig.terminalFilter = filter.name();
                    RtsConfig.terminalSort = sort.name();
                    RtsConfig.save();
                }
                ui.setScrollOffset("terminal_grid", 0);
                refreshAt = 0;
            }));
        }
        ui.openContextMenu("terminal_options", x, y, "", items);
    }

    private void showTree(ItemKey key, int count) {
        ProductionQueue.get().clearLastDiagnosticPlan();
        ProductionQueue.get().addNewEntryWithPinnedRecipe(key, icon(key), count, null);
        CraftingUiApi.get().requestQueuePreview();
        host.openCraftingSubTab("tree");
    }

    private boolean busy() {
        if (!TaskManager.get().terminalBusy()) return false;
        toast.accept(zhEn("有任务正在执行或暂停，请先完成任务", "Finish the active or paused job first"));
        return true;
    }

    private void activate(Row row, boolean one) {
        ItemKey key = row.key();
        ItemStack icon = icon(key);
        if (row.count() <= 0 || (one && GuiScreen.isShiftKeyDown())) {
            host.openQuantityPicker(key, icon);
        } else if (!busy()) {
            int n = fluid(key) ? 1000 : one || icon == null ? 1 : Math.max(1, icon.getMaxStackSize());
            toast.accept(CraftingUiApi.get().fetchFromStorage(key, Math.min(n, row.count())).message);
        }
    }

    private void inventory(int x, int y, int size, int mx, int my) {
        var mc = Minecraft.getMinecraft();
        var pal = RtsTheme.resolvedPalette();
        inventoryGrid = new TerminalInventoryGrid(x, y + 20, size);
        RtsTrueTypeFont.bold(11).draw(zhEn("背包", "Inventory"), x, y + 3, pal.ink);
        boolean held = carrying();
        String hint = held ? zhEn("右键放一个 · Esc 放回", "Right-click one · Esc return")
                : zhEn("右键拆分 · Shift + 左键存仓", "Right-click split · Shift-click store");
        var font = RtsTrueTypeFont.regular(10.5f);
        font.draw(hint, x + size * 9 - 3 - font.width(hint), y + 3, pal.muted);
        for (int i = 0; i < 36; i++) {
            int idx = inventoryGrid.index(i);
            ItemStack stack = mc.thePlayer.inventory.mainInventory[idx];
            int sx = inventoryGrid.x(i), sy = inventoryGrid.y(i);
            boolean hover = slot(sx, sy, size, mx, my, stack,
                    stack == null || stack.stackSize == 1 ? "" : Integer.toString(stack.stackSize), false);
            if (held) continue;
            if (hover && stack != null) {
                hovered = ItemKeyAdapter.fromStack(stack);
                ui.deferTooltip(stack.getDisplayName(), zhEn("Shift + 左键存入仓储 · 中键合成 · R 配方 · U 用途",
                        "Shift + left to store · Middle craft · R recipes · U uses"), mx, my);
            }
            ui.addHit(sx, sy, size - 2, size - 2, () -> {
                if (!GuiScreen.isShiftKeyDown()) { clickInventory(idx, 0); return; }
                if (stack == null || carrying() || busy()) return;
                boolean ok = TaskManager.get().depositTerminalSlot(idx, stack.copy());
                if (!ok && UnifiedStorageBridge.hasLinkedWirelessTerminal(Minecraft.getMinecraft().thePlayer)
                        && !UnifiedStorageBridge.canOpenWirelessStorage(Minecraft.getMinecraft().thePlayer)) {
                    toast.accept(zhEn("请将普通无线终端放进背包，或佩戴处于合成模式的无线合成终端",
                            "Carry the wireless terminal in your inventory or wear a terminal in crafting mode"));
                    return;
                }
                toast.accept(ok ? zhEn("正在存入 ", "Storing ") + stack.getDisplayName()
                        : zhEn("没有可写仓储，或物品已移动", "No writable storage or stack moved"));
            }, () -> clickInventory(idx, 1), stack == null ? null :
                    () -> host.openQuantityPicker(ItemKeyAdapter.fromStack(stack), stack));
        }
    }

    // 只接管本终端拿起的物品。鼠标上的堆栈由原版 GuiContainer 绘制和同步。
    boolean carrying() {
        if (pickupIndex < 0) return false;
        var player = Minecraft.getMinecraft().thePlayer;
        if (player != null && player.inventory.getItemStack() != null) return true;
        pickupIndex = -1;
        return false;
    }

    void placeHeld(int x, int y, int button) {
        if (inventoryGrid == null || button < 0 || button > 1) return;
        int index = inventoryGrid.at(x, y);
        if (index >= 0) clickInventory(index, button);
    }

    private static boolean playerWindow(Minecraft mc) {
        if (mc.thePlayer == null || mc.playerController == null || mc.thePlayer.inventoryContainer == null) return false;
        var open = mc.thePlayer.openContainer;
        return open == mc.thePlayer.inventoryContainer || open instanceof RtsDummyContainer;
    }

    private void clickInventory(int index, int button) {
        var mc = Minecraft.getMinecraft();
        boolean held = carrying();
        if (!playerWindow(mc) || (!held && (mc.thePlayer.inventory.getItemStack() != null
                || TaskManager.get().isAutoControlActive()))) {
            toast.accept(zhEn("容器正在使用，请稍后再移动", "Inventory is busy"));
            return;
        }
        if (!held && mc.thePlayer.inventory.mainInventory[index] == null) return;
        clickPlayerSlot(mc, index, button);
        if (mc.thePlayer.inventory.getItemStack() == null) pickupIndex = -1;
        else if (!held) pickupIndex = index;
    }

    private static void clickPlayerSlot(Minecraft mc, int index, int button) {
        int id = HeadlessContainerHelper.findPlayerInventoryContainerSlot(mc, index);
        var container = mc.thePlayer.inventoryContainer;
        if (id < 0 || id >= container.inventorySlots.size()) return;
        var slot = container.getSlot(id);
        if (slot.inventory != mc.thePlayer.inventory || slot.getSlotIndex() != index) return;
        HeadlessContainerHelper.playerInventoryWindowClick(mc, id, button, 0);
    }

    // 交换后手上的物品可能已变，放回时绝不与第三组物品交换，也不向窗外丢弃。
    boolean returnHeld() {
        if (!carrying()) return true;
        var mc = Minecraft.getMinecraft();
        if (playerWindow(mc)) {
            var inv = mc.thePlayer.inventory;
            for (int pass = 0; pass < 3 && carrying(); pass++) {
                for (int i = 0; i < (pass == 0 ? 1 : 36) && carrying(); i++) {
                    int idx = pass == 0 ? pickupIndex : (i + 9) % 36;
                    ItemStack at = inv.mainInventory[idx], held = inv.getItemStack();
                    if (pass == 1 && at == null || pass == 2 && at != null) continue;
                    if (at != null && (!at.isStackable() || at.stackSize >= at.getMaxStackSize()
                            || !at.isItemEqual(held) || !ItemStack.areItemStackTagsEqual(at, held))) continue;
                    clickPlayerSlot(mc, idx, 0);
                }
            }
        }
        if (!carrying()) return true;
        toast.accept(zhEn("请先放下手上的物品", "Place the held stack first"));
        return false;
    }

    static boolean slot(int x, int y, int size, int mx, int my, ItemStack icon, String count, boolean marked) {
        var pal = RtsTheme.resolvedPalette();
        int n = size - 2;
        boolean hover = mx >= x && mx < x + n && my >= y && my < y + n;
        LiquidGlassRenderer.drawRoundedRect(x, y, n, n, 4, hover ? RtsTheme.withAlpha(pal.accent, 0.30f)
                : RtsTheme.withAlpha(pal.ink, 0.065f));
        if (hover) LiquidGlassRenderer.drawRoundedOutline(x, y, n, n, 4, 1f, pal.accent);
        if (marked) LiquidGlassRenderer.drawCircle(x + 5, y + 5, 2, pal.accent);
        slotContents(x, y, n, icon, count, marked);
        return hover;
    }

    static void slotContents(int x, int y, int n, ItemStack icon, String count, boolean marked) {
        var pal = RtsTheme.resolvedPalette();
        var mc = Minecraft.getMinecraft();
        if (icon != null) LiquidWidgets.drawItemStack(mc, mc.fontRenderer, icon, x + (n - 24) / 2,
                y + Math.max(0, (n - 24 - (count.isEmpty() ? 0 : 9)) / 2));
        if (!count.isEmpty()) {
            var font = RtsTrueTypeFont.bold(9.5f);
            double textW = font.width(count);
            double tx = x + n - textW - 3;
            LiquidGlassRenderer.drawRoundedRect(tx - 2, y + n - 12, textW + 4, 12, 3, pal.trmSurface());
            font.draw(count, tx, y + n - 12, marked ? pal.trmAccentText() : pal.ink);
        }
    }
}
