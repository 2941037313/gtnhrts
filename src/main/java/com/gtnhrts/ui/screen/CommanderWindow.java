package com.gtnhrts.ui.screen;

import com.cleanroommc.modularui.api.UpOrDown;
import com.cleanroommc.modularui.drawable.Stencil;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.screen.UISettings;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.glass.CommanderSkin;
import net.minecraft.client.gui.GuiScreen;
import org.lwjgl.opengl.GL11;

import java.util.function.Consumer;

/**
 * Client-only MUI2 view inside the existing GuiContainer. The host retains ownership of
 * window 0, NEI exclusions and background machine windows. No second container is opened.
 * Coordinates are converted once, at the host boundary, including input and hit testing.
 */
final class CommanderWindow {
    private record Layout(int width, int height, CommanderBounds bounds, String theme, Object palette, Object page) {}
    private ModularScreen screen;
    private Layout layout;
    private boolean pressed;

    void invalidate() { layout = null; }

    void render(GuiScreen host, LiquidWidgets ui, CommanderBounds bounds, Object page,
                int mx, int my, float partial, Consumer<CommanderWidgets> build) {
        int width = UiScaleFrame.widthInt(), height = UiScaleFrame.heightInt();
        String theme = CommanderSkin.themeId();
        var key = new Layout(width, height, bounds, theme, CommanderSkin.palette(), page);
        if (!key.equals(layout)) {
            release();
            screen = mount(host, ui, bounds, width, height, theme, build);
            layout = key;
        }
        var current = screen;
        current.getContext().updateState(mx, my, partial);
        current.onFrameUpdate();
        // MUI enables item lighting and restores its own depth mask. The host may still need to
        // draw its IME, tooltips or world overlay in the same logical coordinate frame.
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_STENCIL_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LIGHTING_BIT | GL11.GL_TEXTURE_BIT);
        try {
            Stencil.reset();
            Stencil.apply(current.getScreenArea(), null);
            try {
                current.drawScreen();
                current.drawForeground();
                current.getContext().drawQueuedForeground();
            } finally {
                Stencil.remove();
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    static ModularScreen mount(GuiScreen host, LiquidWidgets ui, CommanderBounds bounds,
                               int width, int height, String theme, Consumer<CommanderWidgets> build) {
        var panel = ModularPanel.defaultPanel("commander", bounds.w(), bounds.h()).pos(bounds.x(), bounds.y());
        var next = new ModularScreen("gtnhrts", panel);
        next.getContext().setSettings(new UISettings());
        next.constructOverlay(host);
        next.useTheme(theme);
        // MUI overlays have no standalone recipe viewer. The surrounding GuiContainer
        // registers its bounds through RtsNeiGuiHandler and draws NEI exactly once.
        var widgets = new CommanderWidgets(panel, ui, next.getCurrentTheme(), bounds);
        build.accept(widgets);
        next.onResize(width, height);
        return next;
    }

    void tick() {
        if (screen != null) {
            screen.getContext().tick();
            screen.onUpdate();
        }
    }

    private boolean event(int x, int y) {
        if (screen == null || layout == null) return false;
        var context = screen.getContext();
        context.updateState(x, y, 0);
        context.updateEventState();
        screen.onFrameUpdate();
        return true;
    }

    boolean press(int x, int y, int button) {
        if (!event(x, y) || !layout.bounds.contains(x, y)) return false;
        pressed = true;
        if (!screen.onMouseInputPre(button, true)) screen.onMousePressed(button);
        return true;
    }

    boolean wheel(int x, int y, int delta) {
        if (delta == 0 || !event(x, y) || !layout.bounds.contains(x, y)) return false;
        return screen.onMouseScroll(delta > 0 ? UpOrDown.UP : UpOrDown.DOWN, Math.abs(delta));
    }

    boolean drag(int x, int y, int button, long time) {
        return pressed && event(x, y) && screen.onMouseDrag(button, time);
    }

    boolean up(int x, int y, int button) {
        if (!pressed || button < 0) return false;
        pressed = false;
        if (event(x, y) && !screen.onMouseInputPre(button, false)) screen.onMouseRelease(button);
        return true;
    }

    void release() {
        layout = null;
        pressed = false;
        if (screen != null) {
            var manager = screen.getPanelManager();
            screen = null;
            manager.closeAll();
            manager.dispose();
        }
    }
}
