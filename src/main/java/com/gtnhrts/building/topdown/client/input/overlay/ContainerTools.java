package com.gtnhrts.building.topdown.client.input.overlay;

import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.input.RtsClientInputPolicy;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.building.topdown.platform.client.GuiContainerCompat;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.client.gui.inventory.GuiInventory;
import net.minecraft.client.resources.I18n;
import net.minecraft.inventory.Slot;

import java.lang.ref.WeakReference;

import static com.gtnhrts.building.topdown.client.input.overlay.OverlayLayoutHelper.*;
import static com.gtnhrts.client.RtsI18n.zhEn;

/** Shared by the Forge painter, MC mouse routing and NEI item exclusion. All bounds in GUI units. */
public final class ContainerTools {
    private ContainerTools() {}

    private static final int SIZE = 20, GAP = 3;
    private static WeakReference<GuiScreen> open = new WeakReference<>(null);
    private static final Rail EMPTY = new Rail(null, null, null);
    // NEI checks each visible icon every frame. Measure inventory slots and panel geometry only once.
    private static WeakReference<GuiScreen> measured = new WeakReference<>(null);
    private static Rail lastRail = EMPTY;
    private static Bounds lastPanel;
    private static int lastWidth, lastHeight, lastLeft, lastTop;
    private static boolean hadStorage, hadHome;

    public static void invalidate() { measured.clear(); }

    public record Bounds(int left, int top, int right, int bottom) {
        boolean contains(double x, double y) { return x >= left && x < right && y >= top && y < bottom; }
        boolean overlaps(int x, int y, int w, int h) {
            return x < right && y < bottom && x + w > left && y + h > top;
        }
        int width() { return right - left; }
        int height() { return bottom - top; }
    }
    public record Rail(Bounds home, Bounds storage, Bounds panel) {}

    static Rail fit(int sw, int sh, Bounds occupied, boolean home, boolean storage) {
        int count = (home ? 1 : 0) + (storage ? 1 : 0);
        if (count == 0) return EMPTY;
        int height = count * (SIZE + GAP) - GAP;
        int x = occupied.right + GAP, y = Math.max(GAP, Math.min(occupied.top, sh - height - GAP));
        boolean vertical = true;
        if (x + SIZE + GAP > sw) {
            x = occupied.left - GAP - SIZE;
            if (x < GAP) {
                // Full-width screens can still have space over the title, never over a slot.
                y = occupied.top - SIZE - GAP;
                if (y < GAP) y = occupied.bottom + GAP;
                if (y + SIZE + GAP > sh) return EMPTY;
                x = Math.min(sw - GAP, occupied.right) - height;
                if (x < GAP) return EMPTY;
                vertical = false;
            }
        }
        Bounds first = new Bounds(x,y,x + SIZE,y + SIZE);
        if (vertical) y += SIZE + GAP;
        else x += SIZE + GAP;
        Bounds last = count == 1 ? first : new Bounds(x,y,x + SIZE,y + SIZE);
        int left = Math.min(occupied.left, first.left) - GAP;
        int right = Math.max(occupied.right, last.right) + GAP;
        // This space is also the drag constraint for the full storage and crafting overlay.
        Bounds free = right <= sw - left ? new Bounds(right, GAP, sw - GAP, sh - GAP)
                : new Bounds(GAP, GAP, left, sh - GAP);
        if (!storage || free.width() < STORAGE_PANEL_W * .40 || free.height() < 110) free = null;
        return new Rail(home ? first : null, storage ? last : null, free);
    }

    private static boolean homeEnabled(GuiScreen screen) {
        return screen instanceof GuiInventory && Config.isInventoryRtsButtonEnabled()
                && ClientRtsController.get().isProgressionEnabled();
    }

    public static Rail layout(GuiScreen screen) {
        if (!(screen instanceof GuiContainer gui) || !RtsClientInputPolicy.isOverlayContainer(gui))
            return EMPTY;
        boolean home = homeEnabled(gui);
        boolean storage = RtsClientUiStateStore.isContainerOverlayEnabled()
                && ClientRtsController.get().canUseStorageOverlay();
        if (!home && !storage) return EMPTY;
        int left = GuiContainerCompat.guiLeft(gui), top = GuiContainerCompat.guiTop(gui);
        if (measured.get() == screen && lastWidth == gui.width && lastHeight == gui.height
                && lastLeft == left && lastTop == top && hadStorage == storage && hadHome == home) return lastRail;
        int l = left, t = top, r = left + GuiContainerCompat.guiWidth(gui), b = top + GuiContainerCompat.guiHeight(gui);
        if (gui.inventorySlots != null) for (Object obj : gui.inventorySlots.inventorySlots) {
            if (!(obj instanceof Slot slot)) continue;
            int sx = left + slot.xDisplayPosition, sy = top + slot.yDisplayPosition;
            if (sx + 16 < 0 || sy + 16 < 0 || sx > gui.width || sy > gui.height) continue;
            l = Math.min(l, sx - 1);
            t = Math.min(t, sy - 1);
            r = Math.max(r, sx + 17);
            b = Math.max(b, sy + 17);
        }
        lastWidth = gui.width;
        lastHeight = gui.height;
        lastLeft = left;
        lastTop = top;
        hadStorage = storage;
        hadHome = home;
        lastPanel = null;
        measured = new WeakReference<>(screen);
        return lastRail = fit(gui.width, gui.height, new Bounds(l,t,r,b),home,storage);
    }

    public static void close() { open.clear(); invalidate(); }

    public static boolean expanded(GuiScreen screen) {
        return screen != null && open.get() == screen && layout(screen).panel != null;
    }

    public static boolean toggleStorage(GuiScreen screen, double x, double y) {
        Rail rail = layout(screen);
        if (rail.storage == null || !rail.storage.contains(x,y)) return false;
        if (open.get() == screen) close();
        else if (rail.panel != null) open = new WeakReference<>(screen);
        OverlayInputHandler.clearOverlaySearchFocus();
        OverlayInputHandler.endOverlayDrag();
        com.gtnhrts.building.topdown.client.input.RtsClientInputGate.overlayInfoOpen = false;
        return true;
    }

    public static void draw(GuiScreen screen, double x, double y) {
        Rail rail = layout(screen);
        if (rail.home != null) button(screen,rail.home,x,y,RtsIcons.Icon.HOME,false,
                I18n.format("screen.rtsbuilding.inventory.home_button"));
        if (rail.storage != null) {
            boolean selected = open.get() == screen && rail.panel != null;
            String tip = rail.panel == null ? zhEn("侧边空间不足，请减小界面缩放", "Reduce the GUI scale for more space")
                    : selected ? zhEn("收起库存", "Hide storage") : zhEn("打开库存", "Show storage");
            button(screen,rail.storage,x,y,RtsIcons.Icon.STORAGE,selected,tip);
        }
    }

    private static void button(GuiScreen screen, Bounds b, double x, double y, RtsIcons.Icon icon, boolean selected, String label) {
        boolean over = b.contains(x, y);
        var p = CommanderSkin.palette();
        CommanderSkin.tile(p,b.left,b.top,SIZE,SIZE,over,selected);
        RtsIcons.draw(icon,b.left + SIZE / 2d,b.top + SIZE / 2d,15,over || selected ? p.trmAccentText() : p.ink);
        if (over) {
            var f = RtsTrueTypeFont.bold(10);
            int w = (int) Math.ceil(f.width(label)) + 12;
            int tx = Math.max(2,Math.min(screen.width - w - 2,b.right + GAP));
            int ty = b.top > 24 ? b.top - 23 : b.bottom + GAP;
            CommanderSkin.tooltipBox(p,tx,ty,w,20);
            f.draw(label,tx + 6,ty + 10 - f.height()/2,p.ink);
        }
    }

    static Bounds panelSpace() {
        Minecraft mc = Minecraft.getMinecraft();
        GuiScreen screen = mc == null ? null : mc.currentScreen;
        return screen == null || open.get() != screen ? null : layout(screen).panel;
    }

    static OverlayProfile fitProfile(OverlayProfile base, Bounds space) {
        if (space == null) return base;
        boolean stack = base.stackCraftBelow()
                || (CRAFT_PANEL_W + PANEL_GAP + STORAGE_PANEL_W + 2) * base.renderScale() > space.width();
        var fitted = new OverlayProfile(base.guiScale(), base.renderScale(), base.storageRows(), stack);
        double scale = Math.min(base.renderScale(), Math.min(space.width() / (currentOverlayWidth(fitted) + 2d),
                space.height() / (overlayHeight(fitted) + 2d)));
        return new OverlayProfile(base.guiScale(), scale, base.storageRows(), stack);
    }

    public static boolean excludes(GuiContainer gui, int x, int y, int w, int h) {
        if (!(gui instanceof GuiInventory) && !RtsClientUiStateStore.isContainerOverlayEnabled()) return false;
        Rail rail = layout(gui);
        if (rail.home != null && rail.home.overlaps(x,y,w,h) || rail.storage != null && rail.storage.overlaps(x,y,w,h))
            return true;
        if (open.get() != gui || rail.panel == null) return false;
        if (lastPanel == null) {
            var profile = overlayProfile();
            var panel = resolveOverlayLayout(profile);
            var box = toGuiRect(panel.panelX(),panel.panelY(),panel.panelW(),panel.panelH(),profile.renderScale());
            lastPanel = new Bounds(box.x, box.y, box.x + box.width, box.y + box.height);
        }
        return lastPanel.overlaps(x,y,w,h);
    }
}
