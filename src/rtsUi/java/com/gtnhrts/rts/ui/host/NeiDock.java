package com.gtnhrts.rts.ui.host;

import codechicken.nei.LayoutManager;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.guihook.GuiContainerManager;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;

/** Optional NEI boundary. Drawing and input stay with NEI's own GuiContainer hooks. */
public final class NeiDock {
    private NeiDock() { }
    public static boolean visible() {
        try { return NEIClientConfig.isEnabled() && !NEIClientConfig.isHidden(); }
        catch (LinkageError | RuntimeException unavailable) { return false; }
    }
    static boolean focused() {
        try {
            return (LayoutManager.searchField != null && LayoutManager.searchField.focused())
                    || (LayoutManager.quantity != null && LayoutManager.quantity.focused())
                    || LayoutManager.getInputFocused() != null;
        }
        catch (LinkageError | RuntimeException unavailable) { return false; }
    }
    static void blur() {
        try {
            if (LayoutManager.searchField != null && LayoutManager.searchField.focused()) LayoutManager.searchField.setFocus(false);
            if (LayoutManager.quantity != null && LayoutManager.quantity.focused()) LayoutManager.quantity.setFocus(false);
            if (LayoutManager.getInputFocused() != null) LayoutManager.setInputFocused(null);
        }
        catch (LinkageError | RuntimeException unavailable) { }
    }
    static boolean overlayAt(GuiContainer screen, int x, int y) {
        try {
            var manager = GuiContainerManager.getManager(screen);
            return manager != null && manager.objectUnderMouse(x, y);
        } catch (LinkageError | RuntimeException unavailable) { return false; }
    }
    static boolean recipePlaceholder(Container previous) {
        try { return previous instanceof codechicken.nei.util.EmptyContainer; }
        catch (LinkageError unavailable) { return false; }
    }
    static void layout(GuiContainer screen) {
        try { LayoutManager.layout(screen); }
        catch (LinkageError | RuntimeException unavailable) { }
    }
    public static void toggle() {
        try {
            if (NEIClientConfig.isEnabled()) NEIClientConfig.toggleBooleanSetting("inventory.hidden");
        } catch (LinkageError | RuntimeException unavailable) { }
    }
}
