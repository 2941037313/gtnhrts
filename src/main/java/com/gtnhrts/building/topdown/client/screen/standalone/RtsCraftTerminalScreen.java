package com.gtnhrts.building.topdown.client.screen.standalone;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.gtnhrts.building.topdown.client.record.StorageEntry;
import com.gtnhrts.building.topdown.client.util.RtsClientUiUtil;
import com.gtnhrts.ui.core.bottom.BottomBarUiFormats;
import com.gtnhrts.building.topdown.network.RtsPayloadRegistrar;
import com.gtnhrts.building.topdown.network.storage.C2SRtsImportMenuSlotPayload;
import com.gtnhrts.building.topdown.network.storage.C2SRtsLinkedPickupPayload;
import com.gtnhrts.building.topdown.network.storage.C2SRtsReturnCarriedPayload;
import com.gtnhrts.building.topdown.network.storage.RtsStorageSort;
import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import com.gtnhrts.building.topdown.platform.math.MathHelper;
import net.minecraft.util.IChatComponent;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.awt.Rectangle;
import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 工作台容器上的联网仓储侧栏。 */
public final class RtsCraftTerminalScreen extends GuiContainer {
    private static final int VANILLA_BG_W = 176, LINK_PANEL_X_OFF = VANILLA_BG_W + 6, LINK_PANEL_Y_OFF = 4;
    private static final int LINK_PANEL_W = 166, LINK_PANEL_H = 158;
    private static final int LINK_SEARCH_X_OFF = 8, LINK_SEARCH_Y_OFF = 19, LINK_SEARCH_H = 12, LINK_SEARCH_CLEAR_W = 10;
    private static final int LINK_GRID_X_OFF = 8, LINK_GRID_Y_OFF = 35, LINK_COLS = 8, LINK_ROWS = 5;
    private static final int LINK_SLOT_PITCH = 20, LINK_SLOT_SIZE = 18, LINK_GRID_W = LINK_COLS * LINK_SLOT_PITCH;
    private static final int MINI_BUTTON_W = 12, MINI_BUTTON_H = 11, SORT_BUTTON_X_OFF = 40;
    private static final int DIR_BUTTON_X_OFF = SORT_BUTTON_X_OFF + 14;
    private static final int PAGE_PREV_X_OFF = LINK_PANEL_W - 40, PAGE_NEXT_X_OFF = PAGE_PREV_X_OFF + 28;
    private static final int BUTTON_ROW_Y_OFF = 7, CARRIED_IMPORT_W = 48, CARRIED_IMPORT_H = 12;
    private static final int CARRIED_IMPORT_X_OFF = LINK_PANEL_W - CARRIED_IMPORT_W - 8;
    private static final int CARRIED_IMPORT_Y_OFF = LINK_PANEL_H - CARRIED_IMPORT_H - 7;

    private final ContainerWorkbench workbench;
    private final IChatComponent terminalTitle;
    private GuiTextField searchBox;

    public RtsCraftTerminalScreen(ContainerWorkbench menu, InventoryPlayer inventory, IChatComponent title) {
        super(menu);
        this.workbench = menu;
        this.terminalTitle = title;
        this.xSize = VANILLA_BG_W + LINK_PANEL_W + 12;
        this.ySize = 166;
    }

    @Override public void initGui() {
        super.initGui();
        int panelX = this.guiLeft + LINK_PANEL_X_OFF;
        int panelY = this.guiTop + LINK_PANEL_Y_OFF;
        int searchW = LINK_GRID_W - LINK_SEARCH_CLEAR_W - 4;
        this.searchBox = new NoShadowTextField(0, this.fontRendererObj, panelX + LINK_SEARCH_X_OFF + 2,
                panelY + LINK_SEARCH_Y_OFF + 2, searchW, 8);
        this.searchBox.setEnableBackgroundDrawing(false);
        this.searchBox.setCanLoseFocus(true);
        ClientRtsController.get().setStorageSearch("");
        this.searchBox.setText("");
    }

    @Override public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        syncSearchValueFromController();
        drawDefaultBackground();
        super.drawScreen(mouseX, mouseY, partialTicks);
        renderCraftResultFallback();
        if (this.searchBox != null) this.searchBox.drawTextBox();
        renderHoveredLinkedTooltip(mouseX, mouseY);
    }

    @Override protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        var p = CommanderSkin.palette();
        CommanderSkin.window(p, guiLeft, guiTop, VANILLA_BG_W, ySize, 15);
        // The actual container is the sole source of slot positions, including the result slot.
        for (int i = 0; i < workbench.inventorySlots.size(); i++) {
            Slot slot = workbench.getSlot(i);
            int x = guiLeft + slot.xDisplayPosition, y = guiTop + slot.yDisplayPosition;
            CommanderSkin.tile(p, x - .5, y - .5, 17, 17, false, i == 0);
            if (i == 0) RtsIcons.draw(Icon.CHEVRON_RIGHT, x - 20, y + 8, 14, p.muted);
        }
        renderLinkedPanel(graphics(), mouseX, mouseY);
    }

    @Override protected void drawGuiContainerForegroundLayer(int mouseX, int mouseY) {
        String title = terminalTitle == null ? zhEn("工作台", "Crafting") : terminalTitle.getUnformattedText();
        CommanderSkin.centeredLabel(RtsTrueTypeFont.bold(9.5f), Icon.CRAFTING, title,
                VANILLA_BG_W / 2.0, 8, VANILLA_BG_W - 14, CommanderSkin.palette().ink);
    }

    @Override protected void mouseClicked(int mouseX, int mouseY, int button) {
        Slot hovered = com.gtnhrts.building.topdown.platform.client.GuiContainerCompat
                .slotAt(this, mouseX, mouseY);
        if ((button == 0 || button == 1) && GuiScreen.isShiftKeyDown() && hovered != null
                && hovered.getHasStack()) {
            int menuSlot = this.inventorySlots.inventorySlots.indexOf(hovered);
            if (menuSlot >= 0) {
                if (menuSlot != 0 || button == 0) RtsPayloadRegistrar.sendToServer(new C2SRtsImportMenuSlotPayload(menuSlot));
                return;
            }
        }
        if ((button == 0 || button == 1) && handleLinkedPanelClick(mouseX, mouseY, button)) return;
        if (this.searchBox != null) this.searchBox.mouseClicked(mouseX, mouseY, button);
        super.mouseClicked(mouseX, mouseY, button);
    }

    @Override protected void mouseMovedOrUp(int mouseX, int mouseY, int state) {
        super.mouseMovedOrUp(mouseX, mouseY, state);
    }

    @Override public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel == 0) return;
        ScaledResolution sr = new ScaledResolution(this.mc, this.mc.displayWidth, this.mc.displayHeight);
        double x = Mouse.getEventX() * sr.getScaledWidth() / (double) this.mc.displayWidth;
        double y = sr.getScaledHeight() - Mouse.getEventY() * sr.getScaledHeight() / (double) this.mc.displayHeight - 1;
        mouseScrolled(x, y, wheel > 0 ? 1D : -1D);
    }

    boolean mouseScrolled(double mouseX, double mouseY, double wheel) {
        int panelX = this.guiLeft + LINK_PANEL_X_OFF, panelY = this.guiTop + LINK_PANEL_Y_OFF;
        if (!UiRect.contains(panelX, panelY, LINK_PANEL_W, LINK_PANEL_H, mouseX, mouseY)) return false;
        if (wheel > 0) ClientRtsController.get().prevPage();
        else if (wheel < 0) ClientRtsController.get().nextPage();
        return true;
    }

    @Override protected void keyTyped(char typedChar, int keyCode) {
        if (this.searchBox != null && this.searchBox.isFocused()) {
            if (keyCode == Keyboard.KEY_ESCAPE) {
                this.searchBox.setText(""); this.searchBox.setFocused(false); return;
            }
            if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                this.searchBox.setFocused(false); return;
            }
            if (this.searchBox.textboxKeyTyped(typedChar, keyCode)) onSearchChanged(this.searchBox.getText());
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    private void renderLinkedPanel(LegacyGuiGraphics g, int mouseX, int mouseY) {
        ClientRtsController controller = ClientRtsController.get();
        int panelX = guiLeft + LINK_PANEL_X_OFF, panelY = guiTop + LINK_PANEL_Y_OFF;
        var p = CommanderSkin.palette();
        CommanderSkin.window(p, panelX, guiTop, xSize - LINK_PANEL_X_OFF, ySize, LINK_PANEL_Y_OFF + LINK_SEARCH_Y_OFF - 1);
        var font = RtsTrueTypeFont.bold(9);
        int rowY = panelY + BUTTON_ROW_Y_OFF;
        double cy = rowY + MINI_BUTTON_H / 2.0;
        font.draw(zhEn("库存", "Stock"), panelX + LINK_GRID_X_OFF, cy - font.height() / 2, p.ink);
        drawMini(p, panelX + SORT_BUTTON_X_OFF, rowY, mouseX, mouseY, null, sortShort(controller.getStorageSort()));
        drawMini(p, panelX + DIR_BUTTON_X_OFF, rowY, mouseX, mouseY, null, controller.isStorageSortAscending() ? "↑" : "↓");
        drawMini(p, panelX + PAGE_PREV_X_OFF, rowY, mouseX, mouseY, Icon.CHEVRON_LEFT, "");
        drawMini(p, panelX + PAGE_NEXT_X_OFF, rowY, mouseX, mouseY, Icon.CHEVRON_RIGHT, "");
        String page = (controller.getStoragePage() + 1) + "/" + controller.getStorageTotalPages();
        int start = DIR_BUTTON_X_OFF + MINI_BUTTON_W;
        font.drawCentered(font.trim(page, PAGE_PREV_X_OFF - start - 4), panelX + (start + PAGE_PREV_X_OFF) / 2.0,
                cy - font.height() / 2, p.muted);
        int storeX = panelX + CARRIED_IMPORT_X_OFF, storeY = panelY + CARRIED_IMPORT_Y_OFF;
        boolean held = !com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried());
        boolean over = UiRect.contains(storeX, storeY, CARRIED_IMPORT_W, CARRIED_IMPORT_H, mouseX, mouseY);
        if (held) CommanderSkin.primary(p, storeX, storeY, CARRIED_IMPORT_W, CARRIED_IMPORT_H, over);
        else CommanderSkin.tile(p, storeX, storeY, CARRIED_IMPORT_W, CARRIED_IMPORT_H, false, false);
        CommanderSkin.centeredLabel(font, Icon.DOWNLOAD, zhEn("存入", "Store"), storeX + CARRIED_IMPORT_W / 2.0,
                storeY + CARRIED_IMPORT_H / 2.0, CARRIED_IMPORT_W - 4, held ? CommanderSkin.buttonInk(true) : p.muted);

        int searchX = panelX + LINK_SEARCH_X_OFF, searchY = panelY + LINK_SEARCH_Y_OFF;
        CommanderSkin.inputBox(p, searchX, searchY, LINK_GRID_W, LINK_SEARCH_H, false, searchBox != null && searchBox.isFocused());
        int clearX = searchX + LINK_GRID_W - LINK_SEARCH_CLEAR_W;
        boolean hasQuery = searchBox != null && !searchBox.getText().isEmpty();
        RtsIcons.draw(hasQuery ? Icon.CLOSE : Icon.SEARCH, clearX + LINK_SEARCH_CLEAR_W / 2.0,
                searchY + LINK_SEARCH_H / 2.0, 8, hasQuery ? p.ink : p.muted);

        List<StorageEntry> entries = controller.getStorageEntries();
        int maxSlots = Math.min(entries.size(), LINK_COLS * LINK_ROWS);
        int gridX = panelX + LINK_GRID_X_OFF, gridY = panelY + LINK_GRID_Y_OFF;
        for (int i = 0; i < maxSlots; i++) {
            int sx = gridX + i % LINK_COLS * LINK_SLOT_PITCH, sy = gridY + i / LINK_COLS * LINK_SLOT_PITCH;
            CommanderSkin.tile(p, sx, sy, LINK_SLOT_SIZE, LINK_SLOT_SIZE,
                    isHoveringLinkedSlot(mouseX, mouseY, i), false);
            StorageEntry entry = entries.get(i);
            g.renderItem(entry.stack(), sx + 1, sy + 1);
            RtsClientUiUtil.drawSlotCountOverlay(g, fontRendererObj, sx, sy, LINK_SLOT_SIZE,
                    BottomBarUiFormats.compactCount(entry.count()), 0xFFFFFFFF);
        }
    }

    private void renderHoveredLinkedTooltip(int mouseX, int mouseY) {
        StorageEntry entry = getLinkedEntryAt(mouseX, mouseY);
        if (entry != null && !com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(entry.stack())) graphics().renderTooltip(entry.stack(), mouseX, mouseY);
    }

    private boolean handleLinkedPanelClick(double mouseX, double mouseY, int button) {
        ClientRtsController controller = ClientRtsController.get();
        int panelX = guiLeft + LINK_PANEL_X_OFF, panelY = guiTop + LINK_PANEL_Y_OFF;
        int searchX = panelX + LINK_SEARCH_X_OFF, searchY = panelY + LINK_SEARCH_Y_OFF;
        int clearX = searchX + LINK_GRID_W - LINK_SEARCH_CLEAR_W;
        if (UiRect.contains(clearX, searchY, LINK_SEARCH_CLEAR_W, LINK_SEARCH_H, mouseX, mouseY)) {
            searchBox.setText(""); searchBox.setFocused(true); onSearchChanged(""); return true;
        }
        if (UiRect.contains(searchX, searchY, LINK_GRID_W, LINK_SEARCH_H, mouseX, mouseY)) {
            searchBox.setFocused(true); return true;
        }
        if (searchBox != null) searchBox.setFocused(false);
        int rowY = panelY + BUTTON_ROW_Y_OFF;
        if (UiRect.contains(panelX + SORT_BUTTON_X_OFF, rowY, MINI_BUTTON_W, MINI_BUTTON_H, mouseX, mouseY)) { controller.cycleSort(); return true; }
        if (UiRect.contains(panelX + DIR_BUTTON_X_OFF, rowY, MINI_BUTTON_W, MINI_BUTTON_H, mouseX, mouseY)) { controller.toggleSortDirection(); return true; }
        if (UiRect.contains(panelX + PAGE_PREV_X_OFF, rowY, MINI_BUTTON_W, MINI_BUTTON_H, mouseX, mouseY)) { controller.prevPage(); return true; }
        if (UiRect.contains(panelX + PAGE_NEXT_X_OFF, rowY, MINI_BUTTON_W, MINI_BUTTON_H, mouseX, mouseY)) { controller.nextPage(); return true; }
        if (UiRect.contains(panelX + CARRIED_IMPORT_X_OFF, panelY + CARRIED_IMPORT_Y_OFF,
                CARRIED_IMPORT_W, CARRIED_IMPORT_H, mouseX, mouseY)) return returnCarriedToLinked(button == 1 ? 1 : Integer.MAX_VALUE);
        if (!com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried()) && isInsideLinkedGrid(mouseX, mouseY))
            return returnCarriedToLinked(button == 1 ? 1 : Integer.MAX_VALUE);
        int linked = resolveLinkedSlotIndex(mouseX, mouseY);
        if (linked >= 0) {
            List<StorageEntry> entries = controller.getStorageEntries();
            return linked >= entries.size() || pickupFromLinked(entries.get(linked), button == 1 ? 1 : Integer.MAX_VALUE);
        }
        return UiRect.contains(panelX, panelY, LINK_PANEL_W, LINK_PANEL_H, mouseX, mouseY);
    }

    private boolean pickupFromLinked(StorageEntry entry, int requestedAmount) {
        if (entry == null || com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(entry.stack())) return false;
        ItemStack carried = carried();
        int requested = requestedAmount <= 0 ? 1 : requestedAmount, wanted;
        if (com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried)) wanted = Math.min(requested, entry.stack().getMaxStackSize());
        else {
            if (!sameStack(carried, entry.stack())) return false;
            wanted = Math.min(requested, carried.getMaxStackSize() - carried.stackSize);
        }
        if (wanted <= 0) return false;
        applyLocalCarriedPreview(entry.stack(), wanted);
        ItemStack request = entry.stack().copy(); request.stackSize = 1;
        RtsPayloadRegistrar.sendToServer(new C2SRtsLinkedPickupPayload(request, wanted));
        return true;
    }

    private boolean returnCarriedToLinked(int requestedAmount) {
        ItemStack carried = carried();
        if (com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried)) return false;
        ResourceLocation id = com.gtnhrts.building.topdown.platform.registry.RtsRegistries.ITEMS.getNameForObject(carried.getItem());
        if (id == null) return false;
        int amount = Math.max(1, Math.min(requestedAmount, carried.stackSize));
        RtsPayloadRegistrar.sendToServer(new C2SRtsReturnCarriedPayload(id.toString(), amount));
        com.gtnhrts.building.topdown.platform.storage.StackCompat.shrink(carried, amount); setCarried(com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried) ? null : carried); return true;
    }

    private void applyLocalCarriedPreview(ItemStack prototype, int requested) {
        if (prototype == null || com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(prototype)) return;
        ItemStack carried = carried();
        if (com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried)) {
            ItemStack preview = prototype.copy(); preview.stackSize = Math.min(requested, preview.getMaxStackSize()); setCarried(preview); return;
        }
        if (!sameStack(carried, prototype)) return;
        int grow = Math.min(requested, carried.getMaxStackSize() - carried.stackSize);
        if (grow > 0) { com.gtnhrts.building.topdown.platform.storage.StackCompat.grow(carried, grow); setCarried(carried); }
    }

    private ItemStack carried() { return this.mc == null || this.mc.thePlayer == null ? null : this.mc.thePlayer.inventory.getItemStack(); }
    private void setCarried(ItemStack stack) { if (this.mc != null && this.mc.thePlayer != null) this.mc.thePlayer.inventory.setItemStack(stack); }
    private static boolean sameStack(ItemStack a, ItemStack b) { return com.gtnhrts.building.topdown.platform.storage.StackCompat.areItemsEqual(a, b) && ItemStack.areItemStackTagsEqual(a, b); }

    private int resolveLinkedSlotIndex(double mouseX, double mouseY) {
        int gridX = guiLeft + LINK_PANEL_X_OFF + LINK_GRID_X_OFF, gridY = guiTop + LINK_PANEL_Y_OFF + LINK_GRID_Y_OFF;
        if (!UiRect.contains(gridX, gridY, LINK_GRID_W, LINK_ROWS * LINK_SLOT_PITCH, mouseX, mouseY)) return -1;
        int col = MathHelper.floor((mouseX - gridX) / LINK_SLOT_PITCH), row = MathHelper.floor((mouseY - gridY) / LINK_SLOT_PITCH);
        int sx = gridX + col * LINK_SLOT_PITCH, sy = gridY + row * LINK_SLOT_PITCH;
        return UiRect.contains(sx, sy, LINK_SLOT_SIZE, LINK_SLOT_SIZE, mouseX, mouseY) ? row * LINK_COLS + col : -1;
    }
    private boolean isInsideLinkedGrid(double x, double y) { return UiRect.contains(guiLeft + LINK_PANEL_X_OFF + LINK_GRID_X_OFF,
            guiTop + LINK_PANEL_Y_OFF + LINK_GRID_Y_OFF, LINK_GRID_W, LINK_ROWS * LINK_SLOT_PITCH, x, y); }
    private boolean isHoveringLinkedSlot(double x, double y, int i) { return resolveLinkedSlotIndex(x, y) == i; }
    private void onSearchChanged(String value) {
        String next = value == null ? "" : value;
        if (!next.equals(ClientRtsController.get().getStorageSearch())) ClientRtsController.get().setStorageSearch(next);
    }
    private void syncSearchValueFromController() {
        if (searchBox == null || searchBox.isFocused()) return;
        String expected = ClientRtsController.get().getStorageSearch(); if (expected == null) expected = "";
        if (!expected.equals(searchBox.getText())) searchBox.setText(expected);
    }

    public Rectangle getLinkedPanelArea() { return new Rectangle(guiLeft + LINK_PANEL_X_OFF, guiTop + LINK_PANEL_Y_OFF, LINK_PANEL_W, LINK_PANEL_H); }
    public StorageEntry getLinkedEntryAt(double x, double y) {
        int index = resolveLinkedSlotIndex(x, y); List<StorageEntry> entries = ClientRtsController.get().getStorageEntries();
        return index >= 0 && index < entries.size() ? entries.get(index) : null;
    }
    public Rectangle getLinkedSlotAreaAt(double x, double y) {
        int i = resolveLinkedSlotIndex(x, y); if (i < 0) return null;
        return new Rectangle(guiLeft + LINK_PANEL_X_OFF + LINK_GRID_X_OFF + i % LINK_COLS * LINK_SLOT_PITCH,
                guiTop + LINK_PANEL_Y_OFF + LINK_GRID_Y_OFF + i / LINK_COLS * LINK_SLOT_PITCH, LINK_SLOT_SIZE, LINK_SLOT_SIZE);
    }

    private void renderCraftResultFallback() {
        if (this.inventorySlots == null || this.inventorySlots.inventorySlots.isEmpty()) return;
        Slot slot = this.inventorySlots.getSlot(0); if (slot == null || slot.getHasStack()) return;
        // ContainerWorkbench 的服务端结果同步仍是权威；本地没有结果时不伪造物品，避免配方表版本差异造成幽灵产物。
    }

    private void drawMini(Palette p, int x, int y, int mx, int my, Icon icon, String label) {
        boolean over = UiRect.contains(x, y, MINI_BUTTON_W, MINI_BUTTON_H, mx, my);
        CommanderSkin.tile(p, x, y, MINI_BUTTON_W, MINI_BUTTON_H, over, false);
        CommanderSkin.centeredLabel(RtsTrueTypeFont.bold(8.5f), icon, label, x + MINI_BUTTON_W / 2.0,
                y + MINI_BUTTON_H / 2.0, MINI_BUTTON_W, over ? p.trmAccentText() : p.ink);
    }

    private static String sortShort(RtsStorageSort sort) {
        if (sort == RtsStorageSort.QUANTITY) return zhEn("量", "Q");
        if (sort == RtsStorageSort.MOD) return zhEn("模", "M");
        return zhEn("名", "N");
    }

    private LegacyGuiGraphics graphics() { return new LegacyGuiGraphics(this.mc, this.width, this.height); }

    /** 保留原版文本输入与快捷键，按当前主题绘制文字和光标。 */
    private static final class NoShadowTextField extends GuiTextField {
        private final net.minecraft.client.gui.FontRenderer font;
        private final int drawX, drawY, drawW, drawH;
        private NoShadowTextField(int id, net.minecraft.client.gui.FontRenderer font, int x, int y, int w, int h) {
            super(font, x, y, w, h); this.font = font; this.drawX = x; this.drawY = y; this.drawW = w; this.drawH = h;
        }
        @Override public void drawTextBox() {
            if (!getVisible()) return;
            String visible = font.trimStringToWidth(getText(), Math.max(1, drawW - 2), true);
            int textY = drawY + Math.max(0, (drawH - 8) / 2);
            font.drawString(visible, drawX, textY, CommanderSkin.palette().ink, false);
            if (isFocused()) Gui.drawRect(drawX + font.getStringWidth(visible) + 1, textY - 1,
                    drawX + font.getStringWidth(visible) + 2, textY + 9,
                    CommanderSkin.palette().accent);
        }
    }
}
