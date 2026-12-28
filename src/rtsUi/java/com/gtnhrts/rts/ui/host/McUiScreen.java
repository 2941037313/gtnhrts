package com.gtnhrts.rts.ui.host;

import com.gtnhrts.rts.api.ui.PageId;
import com.gtnhrts.rts.api.ui.UiInputEvent;
import java.util.Objects;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.ScaledResolution;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * The single Minecraft GuiScreen adapter. It forwards raw events to HostInputBridge/McUiHost and
 * does not implement page/navigation/input-priority rules. Compile-verified only; no screen is
 * opened headlessly, so Forge/LWJGL/font/IME runtime remains a P147 verification item.
 */
public final class McUiScreen extends GuiScreen {
    private final McUiHost host; private final PageId page;
    private int lastMouseX = Integer.MIN_VALUE, lastMouseY = Integer.MIN_VALUE;
    private int lastFw = -1, lastFh = -1; private double lastGuiScale = -1.0d; private double lastDpr = -1.0d;
    public McUiScreen(McUiHost host, PageId page) { this.host = Objects.requireNonNull(host, "host"); this.page = Objects.requireNonNull(page, "page"); }
    public PageId page() { return page; }
    @Override public void initGui() {
        super.initGui();
        syncViewport();
        host.onScreenOpened(this);
    }
    @Override public void onGuiClosed() { super.onGuiClosed(); host.onScreenClosed(); }
    @Override public boolean doesGuiPauseGame() { return false; }
    @Override public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        syncViewport();
        host.drawScreen(this, mouseX, mouseY, partialTicks, currentGuiScale());
    }
    @Override protected void keyTyped(char typedChar, int keyCode) { /* raw handleKeyboardInput is the single event source */ }
    @Override public void handleKeyboardInput() {
        int key = Keyboard.getEventKey(); char ch = Keyboard.getEventCharacter(); boolean down = Keyboard.getEventKeyState();
        if (key == Keyboard.KEY_F11) { super.handleKeyboardInput(); return; }
        int mods = modifiers();
        UiInputEvent event;
        if (down) event = host.input().keyDown(key, ch, false, ch == '\0' ? "" : String.valueOf(ch), mods);
        else if (key != 0) event = host.input().keyUp(key, ch, false, "", mods);
        else event = null;
        if (event != null) {
            var reply = host.routeInput(event);
            if (down && key == Keyboard.KEY_ESCAPE && !reply.handled() && !reply.stopPropagation()) host.closeScreen();
        }
    }
    @Override public void handleMouseInput() {
        if (mc == null) return;
        int x = Mouse.getEventX(); int y = mc.displayHeight - Mouse.getEventY() - 1; int mods = modifiers();
        int button = Mouse.getEventButton(); UiInputEvent event = null;
        if (button >= 0) {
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
        if (lastFw == mc.displayWidth && lastFh == mc.displayHeight && lastGuiScale == guiScale && lastDpr == dpr) return;
        lastFw = mc.displayWidth; lastFh = mc.displayHeight; lastGuiScale = guiScale; lastDpr = dpr;
        host.updateViewport(mc.displayWidth, mc.displayHeight, guiScale, dpr);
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
