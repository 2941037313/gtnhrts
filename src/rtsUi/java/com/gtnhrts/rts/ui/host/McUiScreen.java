package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import java.util.Objects;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * Let the inventory mods decorate an ordinary GuiContainer. No real window is opened:
 * the player keeps their original container for inventory synchronization and cursor stacks.
 */
public final class McUiScreen extends GuiContainer {
    private static final class ClientContainer extends Container {
        @Override public boolean canInteractWith(EntityPlayer player) { return true; }
        @Override public void onContainerClosed(EntityPlayer player) { }
    }
    private ContainerBounds bounds;
    private boolean docked;
    private final PointerCapture nativePointer = new PointerCapture();
    private final McUiHost host; private final PageId page;
    private int lastMouseX = Integer.MIN_VALUE, lastMouseY = Integer.MIN_VALUE;
    private int lastFw = -1, lastFh = -1; private double lastGuiScale = -1.0d; private double lastDpr = -1.0d;
    public McUiScreen(McUiHost host, PageId page) {
        super(new ClientContainer());
        this.host = Objects.requireNonNull(host, "host");
        this.page = Objects.requireNonNull(page, "page");
    }
    ContainerBounds bounds() { return bounds; }
    public PageId page() { return page; }
    @Override public void initGui() {
        var player = mc.thePlayer;
        var previous = player.openContainer;
        try { super.initGui(); }
        finally {
            // NEI's recipe viewer may leave a placeholder behind when returning here.
            if (player.openContainer == inventorySlots) {
                player.openContainer = previous == null || previous == inventorySlots || NeiDock.recipePlaceholder(previous)
                        ? player.inventoryContainer : previous;
            }
        }
        bounds = null;
        syncViewport();
        host.onScreenOpened(this);
    }
    @Override public void onGuiClosed() {
        nativePointer.resetTransient();
        super.onGuiClosed();
        host.onScreenClosed();
    }
    @Override public boolean doesGuiPauseGame() { return false; }
    @Override public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        syncViewport();
        super.drawScreen(mouseX, mouseY, partialTicks);
    }
    @Override protected void drawGuiContainerBackgroundLayer(float partialTicks, int mouseX, int mouseY) {
        host.drawScreen(this, mouseX, mouseY, partialTicks, currentGuiScale());
    }
    // Never send vanilla outside-window clicks (slot -999) to the server.
    @Override protected void handleMouseClick(Slot slot, int slotId, int button, int mode) { }
    @Override protected void keyTyped(char typedChar, int keyCode) {
        // NEI injects its last-key hook (recipes, usages, hide/show) into GuiContainer.
        // Never let vanilla close or send a close-window packet for this local screen.
        if (keyCode != Keyboard.KEY_ESCAPE && keyCode != mc.gameSettings.keyBindInventory.getKeyCode()) {
            super.keyTyped(typedChar, keyCode);
        }
    }
    @Override public void handleKeyboardInput() {
        int key = Keyboard.getEventKey(); char ch = Keyboard.getEventCharacter(); boolean down = Keyboard.getEventKeyState();
        if (key == Keyboard.KEY_F11 || (docked && !host.modalOpen() && NeiDock.focused())) {
            if (down && key == Keyboard.KEY_ESCAPE) { NeiDock.blur(); return; }
            super.handleKeyboardInput();
            return;
        }
        int mods = modifiers();
        UiInputEvent event;
        if (down || (key == 0 && ch >= 32)) event = host.input().keyDown(key, ch, false, ch == '\0' ? "" : String.valueOf(ch), mods);
        else if (key != 0) event = host.input().keyUp(key, ch, false, "", mods);
        else event = null;
        if (event != null) {
            var reply = host.routeInput(event);
            if (reply.handled() || reply.stopPropagation()) return;
            if (down && (key == Keyboard.KEY_ESCAPE || (key > 0 && key == mc.gameSettings.keyBindInventory.getKeyCode()))) {
                host.closeScreen();
                return;
            }
        }
        super.handleKeyboardInput();
    }
    @Override public void handleMouseInput() {
        if (mc == null) return;
        int x = Mouse.getEventX(); int y = mc.displayHeight - Mouse.getEventY() - 1; int mods = modifiers();
        int button = Mouse.getEventButton(); UiInputEvent event = null;
        int guiX = x * width / mc.displayWidth, guiY = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        boolean outside = !bounds.contains(guiX, guiY) || (docked && NeiDock.overlayAt(this, guiX, guiY));
        // A drag belongs to the recipient of the press, including a release across the dock edge.
        if (nativePointer.pressedMask() != 0 || (outside && !host.modalOpen()
                && !host.pointer().captured() && host.pointer().pressedMask() == 0)) {
            if (button >= 0 && button <= 2) {
                if (Mouse.getEventButtonState()) {
                    nativePointer.mouseDown(button);
                    host.onFocusLost();
                } else nativePointer.mouseUp(button);
            }
            if (button < 0 && Mouse.getEventDWheel() == 0 && outside) host.routeInput(host.input().mouseMove(-1, -1, mods));
            lastMouseX = lastMouseY = Integer.MIN_VALUE;
            super.handleMouseInput();
            return;
        }
        if (button > 2) return;
        if (button >= 0) {
            if (docked && Mouse.getEventButtonState()) NeiDock.blur();
            if (Mouse.getEventButtonState()) { host.pointer().mouseDown(button); event = host.input().mouseDown(x, y, button, mods); }
            else { host.pointer().mouseUp(button); event = host.input().mouseUp(x, y, button, mods); }
        } else {
            int wheel = Mouse.getEventDWheel();
            if (wheel != 0) event = host.input().wheel(x, y, wheel > 0 ? 1 : -1, mods);
            else if (x != lastMouseX || y != lastMouseY) event = host.input().mouseMove(x, y, mods);
        }
        lastMouseX = x; lastMouseY = y;
        if (event != null) host.routeInput(event);
    }
    /** Called by McUiHost on explicit focus loss/emergency cleanup; no synthetic input is created. */
    public void focusLost() { host.onFocusLost(); }
    /** Called by Forge hooks on window resize/fullscreen/font scale changes. */
    public void refreshViewport() { syncViewport(); host.requestRender(); }
    private void syncViewport() {
        if (mc == null) return;
        double guiScale = currentGuiScale();
        double dpr = HostViewport.commanderDpr(mc.displayWidth, mc.displayHeight, guiScale);
        boolean visible = NeiDock.visible();
        if (bounds != null && docked == visible && lastFw == mc.displayWidth && lastFh == mc.displayHeight
                && lastGuiScale == guiScale && lastDpr == dpr) return;
        lastFw = mc.displayWidth; lastFh = mc.displayHeight; lastGuiScale = guiScale; lastDpr = dpr;
        host.updateViewport(mc.displayWidth, mc.displayHeight, guiScale, dpr);
        docked = visible;
        bounds = ContainerBounds.fit(host.viewport().viewport(), width, height, docked);
        guiLeft = bounds.left(); guiTop = bounds.top(); xSize = bounds.width(); ySize = bounds.height();
        if (docked) NeiDock.layout(this);
    }
    private double currentGuiScale() { return mc == null ? 1.0d : new ScaledResolution(mc, mc.displayWidth, mc.displayHeight).getScaleFactor(); }
    private static int modifiers() {
        int m = 0;
        if (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT)) m |= 1;
        if (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL)) m |= 2;
        if (Keyboard.isKeyDown(Keyboard.KEY_LMENU) || Keyboard.isKeyDown(Keyboard.KEY_RMENU)) m |= 4;
        if (Keyboard.isKeyDown(Keyboard.KEY_LMETA) || Keyboard.isKeyDown(Keyboard.KEY_RMETA)) m |= 8;
        return m;
    }
}
