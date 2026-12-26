package com.gtnhrts.ui.screen;

import com.gtnhrts.ui.core.settings.SettingsSectionId;
import com.gtnhrts.ui.glass.UiScaleFrame;
import net.minecraft.client.gui.GuiScreen;
import org.lwjgl.input.Mouse;

/** Forge owns the background and back stack. No player, container or world is required here. */
public class StandaloneSettings extends GuiScreen {
    private final GuiScreen parent;
    private final LiquidWidgets ui = new LiquidWidgets();
    private final LiquidOverlays overlays = new LiquidOverlays();

    protected StandaloneSettings(GuiScreen parent) { this.parent = parent; }

    @Override public void initGui() {
        UiScaleFrame.update(mc);
        if (!overlays.isOpen()) overlays.openSettings(SettingsSectionId.SERVER);
    }

    @Override public void updateScreen() {
        overlays.tick();
        if (!overlays.isOpen() && mc.currentScreen == this) mc.displayGuiScreen(parent);
    }

    private int x(int mouseX) { return UiScaleFrame.fromMcGuiX(mouseX,width); }
    private int y(int mouseY) { return UiScaleFrame.fromMcGuiY(mouseY,height); }

    @Override public void drawScreen(int mouseX, int mouseY, float partial) {
        drawDefaultBackground();
        ui.beginFrame();
        UiScaleFrame.begin(mc);
        try {
            int w = UiScaleFrame.widthInt(), h = UiScaleFrame.heightInt();
            overlays.render(fontRendererObj,ui,w,h,x(mouseX),y(mouseY),overlays::settingsMessage);
            ui.renderPopups(w,h,x(mouseX),y(mouseY));
            ui.renderDeferredTooltip(w,h);
        } finally {
            UiScaleFrame.end();
        }
    }

    @Override protected void keyTyped(char ch, int code) {
        overlays.handleKeyTyped(ui,ch,code,overlays::settingsMessage);
    }

    @Override protected void mouseClicked(int mx, int my, int button) {
        overlays.click(ui,x(mx),y(my),button);
    }

    @Override protected void mouseClickMove(int mx, int my, int button, long time) {
        if (!overlays.drag(x(mx),y(my),button,time)) ui.handleMouseDragged(x(mx),y(my));
    }

    @Override protected void mouseMovedOrUp(int mx, int my, int button) {
        overlays.release(x(mx),y(my),button);
        ui.handleMouseReleased();
    }

    @Override public void handleMouseInput() {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta == 0) return;
        int mx = Mouse.getEventX() * UiScaleFrame.widthInt() / mc.displayWidth;
        int my = UiScaleFrame.heightInt() - Mouse.getEventY() * UiScaleFrame.heightInt() / mc.displayHeight - 1;
        if (!ui.handleMouseWheel(mx,my,delta)) overlays.scrollAt(mx,my,delta);
    }

    @Override public void onGuiClosed() {
        overlays.dispose();
        ui.releaseImeFocus();
        super.onGuiClosed();
    }
}
