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
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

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
    private final InventorySearch search = new InventorySearch();
    private InventoryGrid viewport;
    private boolean stockOnly = RtsConfig.terminalStockOnly;
    private boolean reverse = RtsConfig.terminalReverseSort;
    private int savedScroll;
    private int layoutRevision;
    private boolean folded;
    private InventoryLayout geometry;
    private record Layout(InventoryLayout geometry, int rows, int options, boolean folded,
                          Object orders, long patterns) {}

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
        review(new TerminalReview(key, count, null, null));
    }

    void review(TerminalReview value) {
        cancelReview();
        review = value;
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

    PatternEditor patterns() { return editor; }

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
            savedScroll = 0;
            if (viewport != null) viewport.syncPosition(0);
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
        rows = TerminalCatalog.rows(stock, patterns, matches, text, filter, sort, stockOnly, reverse);
        if (viewport != null) viewport.syncPosition(viewport.offset());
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

    void leave() {
        if (viewport != null) savedScroll = viewport.offset();
        viewport = null;
        inventoryGrid = null;
        hovered = null;
        search.leave();
    }

    Object prepare(LiquidWidgets.TextInput input, boolean modal, CommanderBounds bounds, OrderBoard board) {
        hovered = null;
        if (review != null) {
            if (input.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
            return review.prepare();
        }
        if (!modal) search.enter(ui, input);
        refresh(input.value.trim());
        int slot = NeiBridge.inventorySlotSize(UiScaleFrame.widthInt(), host.width);
        var next = InventoryLayout.fit(bounds, slot, folded);
        if (geometry != null && viewport != null && !geometry.equals(next)) {
            int first = viewport.offset() / geometry.rowPitch() * geometry.columns();
            savedScroll = first / next.columns() * next.rowPitch();
            viewport = null;
        }
        geometry = next;
        boolean side = sideRoom(next);
        return new Layout(next, next.poolRows(rows.size()), layoutRevision, folded,
                side && board.hasOrders() ? board.layoutKey() : null, side ? pinRevision : -1);
    }

    private void updateOptions() {
        RtsConfig.terminalFilter = filter.name();
        RtsConfig.terminalSort = sort.name();
        RtsConfig.terminalStockOnly = stockOnly;
        RtsConfig.terminalReverseSort = reverse;
        RtsConfig.save();
        if (viewport != null) viewport.syncPosition(0);
        savedScroll = 0;
        refreshAt = 0;
        layoutRevision++;
    }

    void build(CommanderWidgets k, LiquidWidgets.TextInput input, OrderBoard board) {
        if (viewport != null) savedScroll = viewport.offset();
        viewport = null;
        if (review != null) {
            buildReview(k);
            return;
        }
        var layout = geometry;
        var searchBox = layout.search();
        int unit = searchBox.h();
        k.content(searchBox.before((unit + 4) * 2), (x, y, w, h, mx, my) ->
                ui.drawTextInputWithIcon(input, x, y, w, h, RtsIcons.Icon.SEARCH));
        k.hit(searchBox.right(unit).move(-unit - 4, 0), (w, h, over) -> {
            var p = k.colors;
            if (over) rect(0, 0, w, h, 4, p.hover);
            var icon = switch (search.mode()) {
                case NORMAL, FOCUS -> RtsIcons.Icon.TARGET;
                case REMEMBER -> RtsIcons.Icon.PIN;
                case NEI -> RtsIcons.Icon.DOCK;
            };
            RtsIcons.draw(icon, w / 2d, h / 2d, 18, search.mode() == SearchMode.NORMAL ? p.muted : p.accent);
            if (over) ui.deferTooltip(search.mode().label(), search.description() + zhEn(" · 点击切换", " · Click to cycle"),
                    k.root.getContext().getAbsMouseX(), k.root.getContext().getAbsMouseY());
        }, mouse -> search.cycle(mouse == 1 ? -1 : 1, ui));
        k.icon(searchBox.right(unit), RtsIcons.Icon.REFRESH, zhEn("检查库存 · 自动走到附近的容器前逐个开箱",
                "Check stock · Walk to each nearby container and open it"),
                () -> toast.accept(busy() ? zhEn("请等当前任务结束再检查库存", "Finish the current task before checking stock")
                        : CraftingUiApi.get().startStorageIndex(true).message));
        var bar = layout.filters();
        int menuWidth = Math.min(112, Math.max(76, bar.w() / 4));
        k.tabs(bar.before(menuWidth + 8), TABS.stream().map(Filter::label).toArray(String[]::new),
                TABS.indexOf(filter), index -> {
                    if (filter != TABS.get(index)) { filter = TABS.get(index); updateOptions(); }
                });
        var menu = bar.right(menuWidth);
        k.button(menu, sortName(sort) + (reverse == (sort == Sort.COUNT) ? " ↑" : " ↓"),
                stockOnly ? RtsIcons.Icon.FILTER : RtsIcons.Icon.CHEVRON_DOWN, stockOnly ? Style.OUTLINE : Style.TEXT,
                stockOnly ? Filter.STOCK.label() : zhEn("排序和筛选", "Sort and filter"),
                () -> options(k.window.x() + menu.x(), k.window.y() + menu.bottom()));
        if (!rows.isEmpty()) {
            viewport = new InventoryGrid(k, layout, () -> rows, savedScroll, this::icon, this::hover, this::click);
            k.root.child(viewport);
        } else k.paint(layout.grid(), (w, h, over) -> {
            if (!rows.isEmpty()) return;
            var p = k.colors;
            rect(0, 0, w, h, 4, p.bg);
            String line = !catalogReady ? zhEn("正在读取配方…", "Reading recipes…")
                    : !query.isEmpty() ? zhEn("没有找到匹配的物品", "No matches")
                    : filter == Filter.PATTERNS ? zhEn("还没有保存样板", "No patterns saved")
                    : stockOnly || filter != Filter.ALL ? zhEn("没有符合条件的物品", "No matching items")
                    : zhEn("搜索配方，或点击“检查库存”逐个开箱", "Search recipes or use Check stock");
            center(line, 0, h / 2 - 14, w, 28, 13, p.muted);
        });
        inventoryGrid = null;
        backpack(k, layout, board);
    }

    private void buildReview(CommanderWidgets k) {
        TerminalReview draft = review;
        if (draft == null) return;
        draft.build(k, host, this::cancelReview,
                () -> { if (review == draft) showTree(draft.key, draft.count, draft.pin); },
                () -> {
                    if (review != draft) return;
                    cancelReview();
                    ProductionQueue queue = ProductionQueue.get();
                    queue.clearLastDiagnosticPlan();
                    int index = queue.addNewEntryWithPinnedRecipe(draft.key, icon(draft.key), draft.count, draft.pin);
                    toast.accept(CraftingUiApi.get().startQueueEntry(index).message);
                });
    }

    private static String sortName(Sort sort) {
        return switch (sort) {
            case COUNT -> zhEn("数量", "Count");
            case NAME -> zhEn("名称", "Name");
            case MOD -> zhEn("模组", "Mod");
        };
    }

    private void options(int x, int y) {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (var choice : Sort.values()) {
            options.add(LiquidWidgets.MenuOption.item(sortName(choice), sort == choice, () -> {
                if (sort == choice) reverse = !reverse;
                else { sort = choice; reverse = false; }
                updateOptions();
            }));
        }
        options.add(LiquidWidgets.MenuOption.item(zhEn("反向排列", "Reverse order"), reverse,
                () -> { reverse = !reverse; updateOptions(); }));
        options.add(LiquidWidgets.MenuOption.item(Filter.STOCK.label(), stockOnly,
                () -> { stockOnly = !stockOnly; updateOptions(); }));
        ui.openContextMenu("inventory_options", x, y, zhEn("排序和筛选", "Sort and filter"), options);
    }

    private void hover(Row entry) {
        var key = entry.key();
        hovered = key;
        String amount = entry.count() + (fluid(key) ? " L" : "");
        String hint = entry.count() == 0 ? zhEn("点击选择合成数量", "Choose an amount to craft")
                : fluid(key) ? zhEn("点击取出 ", "Click to take ") + Math.min(1000, entry.count()) + " L"
                : zhEn("左键取一组 · 右键取一个", "Left stack · Right one");
        if (entry.count() > 0) hint += zhEn(" · 中键或 Shift + 右键合成", " · Middle or Shift-right to craft");
        ui.deferTooltip(key.displayName + "  " + amount + (entry.pattern() ? zhEn(" · 样板", " · Pattern") : ""),
                hint + zhEn(" · R 配方 · U 用途", " · R recipes · U uses"), host.pointerX(), host.pointerY());
    }

    private void click(Row row, int button) {
        if (carrying()) return;
        if (button == 2 || button == 1 && GuiScreen.isShiftKeyDown()) {
            host.openQuantityPicker(row.key(), icon(row.key()));
        } else activate(row, button == 1);
    }

    private void showTree(ItemKey key, int count, String pin) {
        ProductionQueue.get().clearLastDiagnosticPlan();
        ProductionQueue.get().addNewEntryWithPinnedRecipe(key, icon(key), count, pin);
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
        if (row.count() <= 0) {
            host.openQuantityPicker(key, icon);
        } else if (!busy()) {
            int n = fluid(key) ? 1000 : one || icon == null ? 1 : Math.max(1, icon.getMaxStackSize());
            toast.accept(CraftingUiApi.get().fetchFromStorage(key, Math.min(n, row.count())).message);
        }
    }

    private static boolean sideRoom(InventoryLayout layout) {
        return layout.bagPitch() > 0 && layout.bag().w() - 9 * layout.bagPitch() >= 257;
    }

    private void backpack(CommanderWidgets k, InventoryLayout layout, OrderBoard board) {
        int size = layout.bagPitch();
        var b = layout.bag();
        int head = InventoryLayout.BAG_HEADER;
        boolean side = sideRoom(layout) && (board.hasOrders() || !patterns.isEmpty());
        int width = side ? 9 * size : b.w();
        var main = b.left(width);
        k.hit(main.top(head).left(76), (w,h,over) -> {
            int color = over ? k.colors.accent : k.colors.ink;
            RtsIcons.draw(folded ? RtsIcons.Icon.CHEVRON_RIGHT : RtsIcons.Icon.CHEVRON_DOWN,8,h / 2d,12,color);
            strong(zhEn("背包", "Backpack"),18,0,w - 18,h,12,color);
        }, button -> {
            if (button == 0 && !carrying()) {
                folded = !folded;
                layoutRevision++;
            }
        });
        if (size <= 0) return;
        k.paint(main.top(head).after(76), (w, h, over) -> {
            String hint = carrying() ? zhEn("右键放一个 · Esc 放回原位", "Right-click one · Esc return")
                    : w >= 208 ? zhEn("右键拆分 · Shift + 左键存入仓库", "Right-click split · Shift-click store")
                    : zhEn("Shift + 左键存入仓库", "Shift-click to store");
            right(hint,0,0,w - 2,h,11,k.colors.muted);
        });
        var start = main.below(head).move((main.w() - size * 9) / 2, 0);
        inventoryGrid = new TerminalInventoryGrid(k.window.x() + start.x(), k.window.y() + start.y(), size);
        for (int row : new int[]{0, 3}) {
            var grid = InventoryGrid.backpack(k, inventoryGrid, row * 9, row == 0 ? 3 : 1, size,
                    this::inventoryStack, this::hoverStack, this::pressStack);
            k.root.child(grid.pos(start.x(), start.y() + row * size + (row == 0 ? 0 : InventoryLayout.HOTBAR_GAP)));
        }
        if (!side) return;
        var room = b.after(width + k.pad * 2);
        if (board.hasOrders()) {
            board.inventoryQueue(k,room);
        } else {
            k.button(room.top(head).left(120), zhEn("我的配方", "My recipes"), RtsIcons.Icon.CHEVRON_RIGHT,
                    Style.TEXT, null, () -> host.openCraftingSubTab("pinned"));
            var shortcuts = patterns.entrySet().stream().map(entry -> new Row(entry.getValue(),0,true)).toList();
            var slots = room.below(head);
            var section = new InventoryLayout(slots.top(0), slots.top(0), slots, slots.bottom(0),
                    Math.max(1,(slots.w() - InventoryLayout.SCROLLBAR) / size), size, 0);
            k.root.child(new InventoryGrid(k, section, () -> shortcuts, 0, this::icon, row -> {
                hovered = row.key();
                k.tooltip(row.key().displayName + zhEn(" · 点击合成", " · Click to craft"));
            }, (row, button) -> {
                if (!carrying() && button == 0 && patterns.containsKey(row.key().canonicalKey()))
                    host.openQuantityPicker(row.key(), icon(row.key()));
            }));
        }
    }

    private ItemStack inventoryStack(int index) {
        var player = Minecraft.getMinecraft().thePlayer;
        return player == null ? null : player.inventory.mainInventory[index];
    }

    private void hoverStack(ItemStack stack) {
        if (carrying()) return;
        hovered = ItemKeyAdapter.fromStack(stack);
        ui.deferTooltip(stack.getDisplayName(), zhEn("Shift + 左键存入仓库 · 中键合成 · R 配方 · U 用途",
                "Shift-click to store · Middle craft · R recipes · U uses"), host.pointerX(), host.pointerY());
    }

    private void pressStack(int index, int button) {
        var stack = inventoryStack(index);
        if (carrying()) return;
        if (button == 2) {
            if (stack != null) host.openQuantityPicker(ItemKeyAdapter.fromStack(stack), stack);
            return;
        }
        if (button == 1 || !GuiScreen.isShiftKeyDown()) { clickInventory(index, button); return; }
        if (stack == null || busy()) return;
        boolean ok = TaskManager.get().depositTerminalSlot(index, stack.copy());
        var player = Minecraft.getMinecraft().thePlayer;
        if (!ok && UnifiedStorageBridge.hasLinkedWirelessTerminal(player) && !UnifiedStorageBridge.canOpenWirelessStorage(player)) {
            toast.accept(zhEn("请把无线终端放进背包，或佩戴已切到合成模式的无线合成终端",
                    "Carry your terminal or wear a terminal in crafting mode"));
            return;
        }
        toast.accept(ok ? zhEn("正在存入 ", "Storing ") + stack.getDisplayName()
                : zhEn("没有能存放的容器，或物品已移动", "No writable storage or stack moved"));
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
