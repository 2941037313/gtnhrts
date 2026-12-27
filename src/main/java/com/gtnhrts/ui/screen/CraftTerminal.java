package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.compat.FunctionalDrawer;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.ui.planner.RtsDummyContainer;
import com.gtnhrts.production.recipe.*;
import com.gtnhrts.ui.glass.*;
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
    private CommanderBounds noticeArea;
    private int pickupIndex = -1;
    private long lastClick;
    private final InventorySearch search = new InventorySearch();
    private InventoryGrid viewport;
    private boolean stockOnly = RtsConfig.terminalStockOnly;
    private boolean reverse = RtsConfig.terminalReverseSort;
    private final InventoryLayout.Scroll savedScroll = new InventoryLayout.Scroll();
    private int layoutRevision;
    private boolean folded;
    private InventoryLayout geometry;
    enum Empty { READING, UNSCANNED, NO_MATCH, NO_PATTERNS, EMPTY }
    private record Layout(InventoryLayout geometry, int rows, int options, boolean folded,
                          Empty empty, String query, long recipes, boolean nei) {}

    private Empty emptyState() {
        if (!rows.isEmpty()) return null;
        var tasks = TaskManager.get();
        if (!catalogReady || tasks.manualInspection() || tasks.inspectionHighlight(false) != null) return Empty.READING;
        if (query != null && !query.isEmpty() || stockOnly || filter == Filter.ITEMS || filter == Filter.FLUIDS)
            return Empty.NO_MATCH;
        if (filter == Filter.PATTERNS) return Empty.NO_PATTERNS;
        return StationRegistry.get().getCachedStorageCount() == 0 ? Empty.UNSCANNED : Empty.EMPTY;
    }

    CraftTerminal(LiquidCommanderScreen host, LiquidWidgets ui, Consumer<String> toast) {
        this.host = host;
        this.ui = ui;
        this.toast = toast;
        // Older profiles stored STOCK as a tab. Reflect it in the toggle without rewriting the profile.
        if (filter == Filter.STOCK) {
            filter = Filter.ALL;
            stockOnly = true;
        }
        editor = new PatternEditor(ui, toast, host);
    }

    CommanderBounds noticeArea() { return noticeArea; }

    void invalidate() {
        query = null;
        refreshAt = 0;
        icons.clear();
    }

    void importPattern(ItemKey item, String pin) {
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
            resetScroll();
            matches = text.isEmpty() ? List.of() : CraftingUiApi.get().searchItems(text, 100)
                    .stream().filter(result -> result.craftable).map(result -> result.key).toList();
        }
        if (pinRevision != queue.manualPinsRevision() || changed) {
            pinRevision = queue.manualPinsRevision();
            patterns.clear();
            for (var saved : SavedPattern.all()) {
                if (!saved.preferred()) continue;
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
        if (hovered == null || ui.isPopupOpen() || ui.hasFocusedInput()) return false;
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

    private void resetScroll() {
        savedScroll.reset();
        if (viewport != null) viewport.syncPosition(0);
    }

    private void detachGrid() {
        if (viewport != null) savedScroll.save(geometry, viewport.offset());
        viewport = null;
    }

    void leave() {
        detachGrid();
        inventoryGrid = null;
        noticeArea = null;
        hovered = null;
        search.leave();
    }

    Object prepare(LiquidWidgets.TextInput input, boolean modal, CommanderBounds bounds) {
        hovered = null;
        if (!modal) search.enter(ui, input);
        // Keep the destination slots still while moving a stack, even if the network changes size.
        if (!carrying()) refresh(input.value.trim());
        var next = InventoryLayout.fitWithBag(bounds, host.slotPitch(), folded, RtsConfig.uiBackpackPitch);
        if (!next.equals(geometry)) detachGrid();
        geometry = next;
        var empty = emptyState();
        return new Layout(next, next.poolRows(rows.size()), layoutRevision, folded, empty,
                empty == Empty.NO_MATCH ? query : null, pinRevision,
                empty == Empty.NO_MATCH && NeiBridge.isCommanderNeiActive());
    }

    private void updateOptions() {
        RtsConfig.terminalFilter = filter.name();
        RtsConfig.terminalSort = sort.name();
        RtsConfig.terminalStockOnly = stockOnly;
        RtsConfig.terminalReverseSort = reverse;
        RtsConfig.save();
        resetScroll();
        refreshAt = 0;
        layoutRevision++;
    }

    void build(CommanderWidgets k, LiquidWidgets.TextInput input, TerminalDividers dividers) {
        detachGrid();
        var layout = geometry;
        dividers.backpack(k, layout);
        var searchBox = layout.search();
        int unit = searchBox.h();
        k.content(searchBox.before(unit + 4), (x, y, w, h, mx, my) ->
                ui.drawTextInputWithIcon(input, x, y, w, h, RtsIcons.Icon.SEARCH));
        k.hit(searchBox.right(unit), (w, h, over) -> {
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
        var filters = layout.filters();
        k.icon(filters.right(unit), RtsIcons.Icon.SCAN_STORAGE, zhEn("检查库存 · 已同步的抽屉无需开箱",
                "Check stock · Synced drawers need no visit"), host::checkStock);
        var bar = filters.before(unit + 4);
        boolean compact = bar.w() < 405;
        int menuWidth = Math.min(92, Math.max(56, bar.w() / 5));
        int toggleWidth = compact ? 32 : bar.w() < 430 ? 76 : 88;
        var toggle = bar.right(toggleWidth);
        var menu = bar.before(toggleWidth + 4).right(menuWidth);
        k.tabs(bar.before(menuWidth + toggleWidth + 8), TABS.stream().map(Filter::label).toArray(String[]::new),
                new RtsIcons.Icon[]{RtsIcons.Icon.CRAFTING, RtsIcons.Icon.ITEM, RtsIcons.Icon.FLUID, RtsIcons.Icon.PATTERN},
                TABS.indexOf(filter), index -> {
                    if (filter != TABS.get(index)) { filter = TABS.get(index); updateOptions(); }
                });
        k.button(menu, sortName(sort) + (reverse == (sort == Sort.COUNT) ? " ↑" : " ↓"),
                RtsIcons.Icon.SORT, Style.TEXT, zhEn("排序 · ", "Sort · ") + sortName(sort),
                () -> options(k.window.x() + menu.x(), k.window.y() + menu.bottom()));
        k.hit(toggle, (w, h, over) -> {
            var p = k.colors;
            if (over || stockOnly) rect(0, 0, w, h, 4, stockOnly ? p.trmAccentSoft() : p.hover);
            int color = stockOnly ? p.accent : p.ink;
            RtsIcons.draw(stockOnly ? RtsIcons.Icon.CHECK : RtsIcons.Icon.FILTER, compact ? w / 2d : 12, h / 2d, 14, color);
            if (!compact) center(zhEn("只看已有", "In stock"), 19, 0, w - 19, h, 12, color);
            if (over) k.tooltip(zhEn("只显示仓库里有的物品和流体", "Only show stored items and fluids"));
        }, mouse -> { if (mouse == 0) { stockOnly = !stockOnly; updateOptions(); } });
        if (!rows.isEmpty() && layout.grid().h() > 0) {
            viewport = new InventoryGrid(k, layout, () -> rows, savedScroll.offset(layout), this::icon, this::hover, this::click);
            k.root.child(viewport);
        } else if (rows.isEmpty()) empty(k, layout.grid(), emptyState());
        inventoryGrid = null;
        backpack(k, layout);
        var foot = layout.bag().top(InventoryLayout.BAG_HEADER);
        var count = foot.after(Math.max(86, foot.w() - 210));
        k.paint(count, (w,h,over) -> {
            if (viewport == null || rows.isEmpty() || carrying()) return;
            int offset = viewport.offset(), total = rows.size();
            String range = layout.firstVisible(offset, total) + "–" + layout.lastVisible(offset, total);
            String value = w < 156 ? range + " / " + total
                    : zhEn(total + " 项 · 显示 " + range, total + (total == 1 ? " item" : " items") + " · " + range);
            right(value, 0, 0, w - 2, h, 11, k.colors.muted);
        });
        var area = layout.noticeArea(true);
        noticeArea = area == null ? null : area.move(k.window.x(), k.window.y());
    }

    private void empty(CommanderWidgets k, CommanderBounds grid, Empty state) {
        var message = grid.below(Math.max(0, (grid.h() - 50) / 2)).top(22);
        if (state == Empty.NO_MATCH || state == Empty.NO_PATTERNS) {
            k.illustration(grid.top(message.y() - grid.y()).above(8), state == Empty.NO_MATCH
                    ? RtsPixelIcons.PixelIcon.EMPTY_SEARCH : RtsPixelIcons.PixelIcon.EMPTY_PATTERNS);
        }
        k.paint(message, (w, h, over) -> {
            var report = state == Empty.READING ? TaskManager.get().taskReport() : null;
            String line = switch (state) {
                case READING -> report == null || !catalogReady ? zhEn("正在读取库存…", "Reading stock…") : report.step();
                case UNSCANNED -> zhEn("还没有读取库存", "Stock has not been checked yet");
                case NO_MATCH -> query == null || query.isBlank() ? zhEn("没有符合筛选条件的物品", "No matching items")
                        : zhEn("没有找到“" + query + "”", "No results for “" + query + "”");
                case NO_PATTERNS -> zhEn("还没有样板", "No patterns yet");
                case EMPTY -> zhEn("工作范围内的容器都是空的", "Containers in range are empty");
            };
            center(line, 0, 0, w, h, 13, k.colors.muted);
            if (over) k.tooltip(line);
        });
        if (grid.h() < 48 || state == Empty.READING) return;
        boolean nei = state == Empty.NO_MATCH && query != null && !query.isBlank() && NeiBridge.isCommanderNeiActive();
        var action = grid.below(message.bottom() - grid.y()).top(26).inset(Math.max(0, (grid.w() - (nei ? 278 : 178)) / 2), 0);
        if (state == Empty.NO_MATCH || state == Empty.NO_PATTERNS) {
            k.button(nei ? action.cell(0, 2, 6) : action, zhEn("清空搜索和筛选", "Clear filters"), Style.OUTLINE, () -> {
                host.clearTerminalSearch();
                filter = Filter.ALL;
                stockOnly = false;
                updateOptions();
            });
            if (nei) k.button(action.cell(1, 2, 6), zhEn("在 NEI 中查找", "Find in NEI"),
                    Style.OUTLINE, () -> NeiBridge.inventoryQuery(query));
        } else {
            k.button(action, zhEn("检查库存", "Check stock"), Style.OUTLINE, host::checkStock);
        }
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
        ui.openContextMenu("inventory_options", x, y, zhEn("排序方式", "Sort by"), options);
    }

    private void hover(Row entry) {
        if (host.isModalOpen()) return;
        var key = entry.key();
        hovered = key;
        String amount = entry.count() + (fluid(key) ? " L" : "");
        String hint = entry.count() == 0 ? zhEn("选择合成数量", "Choose amount")
                : fluid(key) ? zhEn("取出 ", "Take ") + Math.min(1000, entry.count()) + " L" : "";
        ui.deferTooltip(key.displayName + (entry.count() > 0 ? "  " + amount : "")
                + (entry.pattern() ? zhEn(" · 样板", " · Pattern") : ""), hint, host.pointerX(), host.pointerY());
    }

    private void click(Row row, int button) {
        if (carrying()) return;
        if (button == 2 || button == 1 && GuiScreen.isShiftKeyDown()) {
            host.openQuantityPicker(row.key(), icon(row.key()));
        } else activate(row, button == 1);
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

    private void backpack(CommanderWidgets k, InventoryLayout layout) {
        int size = layout.bagPitch();
        var main = layout.bag();
        int head = InventoryLayout.BAG_HEADER;
        k.hit(main.top(head).left(76), (w,h,over) -> {
            int color = over ? k.colors.accent : k.colors.ink;
            RtsIcons.draw(size == 0 ? RtsIcons.Icon.CHEVRON_RIGHT : RtsIcons.Icon.CHEVRON_DOWN,8,h / 2d,12,color);
            strong(zhEn("背包", "Backpack"),18,0,w - 18,h,12,color);
            if (over && !carrying()) k.tooltip(zhEn("右键拆分 · Shift + 左键存入仓库", "Right-click to split · Shift-click to store"));
        }, button -> {
            if (button == 0 && !carrying()) {
                folded = !folded;
                layoutRevision++;
            }
        });
        if (size <= 0) return;
        k.paint(main.top(head).after(76), (w, h, over) -> {
            if (carrying()) right(zhEn("Esc 放回", "Esc to return"),0,0,w - 2,h,11,k.colors.muted);
        });
        var start = main.below(head);
        inventoryGrid = layout.backpack(k.window.x(), k.window.y());
        for (int row : new int[]{0, 3}) {
            var grid = InventoryGrid.backpack(k, inventoryGrid, row * 9, row == 0 ? 3 : 1,
                    this::inventoryStack, this::hoverStack, this::pressStack);
            k.root.child(grid.pos(start.x(), inventoryGrid.y(row * 9) - k.window.y()));
        }
    }

    private ItemStack inventoryStack(int index) {
        var player = Minecraft.getMinecraft().thePlayer;
        return player == null ? null : player.inventory.mainInventory[index];
    }

    private void hoverStack(ItemStack stack) {
        if (host.isModalOpen()) return;
        hovered = ItemKeyAdapter.fromStack(stack);
        String name = stack.getDisplayName() + (stack.stackSize > 1 ? " × " + stack.stackSize : "");
        var fluid = ItemKeyAdapter.getContainedFluid(stack.copy());
        if (fluid != null && (UnifiedStorageBridge.ae2FluidExchange(stack, null) != null
                || FunctionalDrawer.exchange(stack, null) != null)) {
            ui.deferTooltip(name + " · " + fluid.amount + " mB",
                    zhEn("Shift + 左键 存整叠  ·  Ctrl + Shift + 左键 卸液一件",
                            "Shift-click to store the stack  ·  Ctrl + Shift-click to drain one"),
                    host.pointerX(), host.pointerY());
        } else ui.deferTooltip(name, host.pointerX(), host.pointerY());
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
        if (GuiScreen.isCtrlKeyDown()) {
            boolean stored = TaskManager.get().depositTerminalFluid(index, stack.copy());
            toast.accept(stored ? TaskManager.get().getLastNotice()
                    : zhEn("需要兼容的已装液容器和可写 ME 终端或流体抽屉",
                            "Requires a filled container and writable ME terminal or fluid drawer"));
            return;
        }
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
        var pal = CommanderSkin.palette();
        int n = size - 2;
        boolean hover = mx >= x && mx < x + n && my >= y && my < y + n;
        CommanderWidgets.inventorySlot(pal, x, y, n, n, hover, marked);
        slotContents(x, y, n, icon, count, marked);
        return hover;
    }

    static void slotContents(int x, int y, int n, ItemStack icon, String count, boolean marked) {
        int art = Math.max(10, n - 2 * InventoryLayout.iconInset(n));
        drawStack(icon, x + (n - art) / 2, y + (count.isEmpty() ? (n - art) / 2 : 1), art);
        SlotBadge.draw(count, x, y, n, 0xFFFFFFFF);
    }

    static void drawStack(ItemStack icon, int x, int y, int size) {
        if (icon == null || size <= 0) return;
        var mc = Minecraft.getMinecraft();
        org.lwjgl.opengl.GL11.glPushMatrix();
        try {
            org.lwjgl.opengl.GL11.glTranslatef(x, y, 0);
            org.lwjgl.opengl.GL11.glScalef(size / 24f, size / 24f, 1f);
            LiquidWidgets.drawItemStack(mc, mc.fontRenderer, icon, 0, 0);
        } finally {
            org.lwjgl.opengl.GL11.glPopMatrix();
        }
    }
}
