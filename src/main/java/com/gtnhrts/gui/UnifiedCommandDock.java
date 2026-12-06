package com.gtnhrts.gui;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.projection.RtsPlannerLinePanel;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.tinkers.TinkersRecipeBridge;
import com.gtnhrts.world.StationRegistry;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.client.screen.blueprint.BlueprintPanel;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified collapsible/expandable Command Dock at the bottom of the center RTS viewport
 * (strictly bounded between left NEI Bookmarks and right NEI Item Grid, sitting above
 * NEI's bottom search bar).
 *
 * <p>Merges RTS Projection controls, Auto-Crafting ({@link RtsCommanderGui} Queue / Recipe Tree /
 * Base Stations / Tinkers' Tool Designer), Blueprints ({@link BlueprintPanel}), and GTNH Planner
 * Line ({@link RtsPlannerLinePanel}) into one seamless pure-client interface.</p>
 */
public final class UnifiedCommandDock {

    public enum DockTab {
        WORLD,
        QUEUE,
        RECIPE_TREE,
        STATIONS,
        TINKERS,
        BLUEPRINTS,
        PLANNER
    }

    public static final int TAB_BAR_H = 22;
    public static final int NEI_SEARCH_BAR_CLEARANCE = 26;

    private static final int COL_TEXT = PlannerTheme.INK;
    private static final int COL_MUTED = PlannerTheme.MUTED;
    private static final int COL_GOLD = PlannerTheme.GOLD;
    private static final int COL_SELECTION = PlannerTheme.SELECTION;
    private static final int COL_OK = PlannerTheme.OK_INK;
    private static final int COL_ERR = PlannerTheme.RED_INK;

    private static final class TabChip {
        final DockTab tab;
        final String label;
        final int x, y, w, h;

        TabChip(DockTab tab, String label, int x, int y, int w, int h) {
            this.tab = tab;
            this.label = label;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private BuilderScreen screen;
    private ClientRtsController controller;
    private DockTab activeTab = DockTab.WORLD;

    private final List<TabChip> tabChips = new ArrayList<>();
    private int consoleBtnX, consoleBtnY, consoleBtnW, consoleBtnH;
    private int collapseBtnX, collapseBtnY, collapseBtnW, collapseBtnH;
    private int facingBtnX, facingBtnY, facingBtnW, facingBtnH;
    private int clearSelBtnX, clearSelBtnY, clearSelBtnW, clearSelBtnH;

    private int dockX, dockY, dockW, dockH;
    private int bodyX, bodyY, bodyW, bodyH;

    public void init(BuilderScreen screen, ClientRtsController controller) {
        this.screen = screen;
        this.controller = controller;
        updateGeometry();
    }

    public DockTab getActiveTab() {
        return activeTab;
    }

    public boolean isExpanded() {
        return activeTab == DockTab.BLUEPRINTS || activeTab == DockTab.PLANNER;
    }

    public boolean isBlueprintTabActive() {
        return activeTab == DockTab.BLUEPRINTS;
    }

    public boolean isAutoCraftTabActive() {
        return activeTab == DockTab.QUEUE || activeTab == DockTab.RECIPE_TREE;
    }

    public void collapseToWorld() {
        this.activeTab = DockTab.WORLD;
        updateGeometry();
    }

    private void openTrConsoleForTab(DockTab tab) {
        if (controller != null && controller.isEnabled()) {
            controller.setLocalCameraEnabled(false, false);
        }
        com.gtnhrts.ui.screen.LiquidCommanderScreen screen;
        if (tab == DockTab.STATIONS) {
            screen = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.STORAGE);
            screen.openStorageSubTab("stations");
        } else if (tab == DockTab.TINKERS) {
            screen = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.TINKERS);
        } else if (tab == DockTab.RECIPE_TREE) {
            screen = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.CRAFTING);
            screen.openCraftingSubTab("tree");
        } else {
            screen = new com.gtnhrts.ui.screen.LiquidCommanderScreen(com.gtnhrts.ui.screen.LiquidCommanderScreen.Route.CRAFTING);
            screen.openCraftingSubTab("queue");
        }
        Minecraft.getMinecraft().displayGuiScreen(screen);
    }

    public void setActiveTab(DockTab tab) {
        if (tab == null) tab = DockTab.WORLD;
        if (tab == DockTab.QUEUE || tab == DockTab.RECIPE_TREE || tab == DockTab.STATIONS || tab == DockTab.TINKERS) {
            this.activeTab = DockTab.WORLD;
            openTrConsoleForTab(tab);
            return;
        }
        this.activeTab = tab;
        if (tab == DockTab.PLANNER) {
            RtsPlannerLinePanel.get().refreshNow();
        }
        updateGeometry();
    }

    public void toggleCommanderTab(DockTab target) {
        if (target == null || target == DockTab.WORLD) {
            collapseToWorld();
            return;
        }
        if (this.activeTab == target) {
            collapseToWorld();
        } else {
            setActiveTab(target);
        }
    }

    public void onQueueMutatedFromNei() {
        // ProductionQueue is live-read directly by TRM-UI LiquidCommanderScreen
    }

    public void onStorageSyncArrived() {
        // Storage snapshots are live-read directly by TRM-UI LiquidCommanderScreen
    }

    public void updateGeometry() {
        if (screen == null) return;
        int left = screen.centerLeftX();
        int width = screen.centerWidth();
        int bottomEdge = Math.max(screen.topBarBottomY() + TAB_BAR_H + 8,
                screen.height - NEI_SEARCH_BAR_CLEARANCE);

        int height;
        if (activeTab == DockTab.WORLD) {
            height = TAB_BAR_H;
        } else {
            int maxAvail = Math.max(120, bottomEdge - screen.topBarBottomY() - 8);
            int preferred = Math.min(264, Math.max(168, (int) (screen.height * 0.62D)));
            height = Math.min(maxAvail, preferred);
        }

        this.dockX = left;
        this.dockW = Math.max(200, width);
        this.dockH = height;
        this.dockY = bottomEdge - height;

        this.bodyX = dockX + 1;
        this.bodyY = dockY + TAB_BAR_H;
        this.bodyW = Math.max(198, dockW - 2);
        this.bodyH = Math.max(0, dockH - TAB_BAR_H - 1);
    }

    public int topY() {
        updateGeometry();
        return dockY;
    }

    public boolean contains(double mouseX, double mouseY) {
        updateGeometry();
        return mouseX >= dockX && mouseX < dockX + dockW
                && mouseY >= dockY && mouseY < dockY + dockH;
    }

    public boolean isSearchFocused() {
        return activeTab == DockTab.BLUEPRINTS && BlueprintPanel.isSearchFocused();
    }

    // ======================== Render ========================

    public void render(LegacyGuiGraphics g, int mouseX, int mouseY) {
        if (screen == null) return;
        updateGeometry();
        FontRenderer font = screen.font();
        if (font == null) return;

        // Sleek TRM-UI rounded dock surface matching active RtsTheme
        com.gtnhrts.ui.theme.RtsTheme.Palette pal = com.gtnhrts.ui.theme.RtsTheme.resolvedPalette();
        int dockBg = com.gtnhrts.ui.theme.RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.96f);
        com.gtnhrts.ui.glass.LiquidGlassRenderer.resetFrameState();
        com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                dockX, dockY, dockW, dockH, 6.0, dockBg, dockBg,
                isExpanded() ? pal.trmLine() : pal.trmHairline(), 0.75f,
                pal.dark ? 0.36f : 0.14f, 10.0f, 3.0f, 0f, -1f);
        if (isExpanded()) {
            com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect(
                    dockX + 4, dockY + TAB_BAR_H - 1, dockW - 8, 1.0, 0.5, pal.trmHairline());
        }

        buildTabStrip(font);

        // Draw TRM-UI rounded pill tabs
        for (TabChip chip : tabChips) {
            boolean active = chip.tab == activeTab;
            boolean hover = chip.contains(mouseX, mouseY);
            int fill = active ? pal.accent : (hover ? pal.trmInkHover() : pal.trmGroupBg());
            int edge = active ? pal.accent : (hover ? pal.trmLine() : pal.trmHairline());
            com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                    chip.x, chip.y, chip.w, chip.h, 4.0, fill, fill, edge, 0.7f, 0f, 0f, 0f, 0f, -1f);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            int textCol = active ? pal.onAccent() : (hover ? pal.ink : pal.muted);
            int tx = chip.x + Math.max(2, (chip.w - font.getStringWidth(chip.label)) / 2);
            int ty = chip.y + Math.max(1, (chip.h - font.FONT_HEIGHT) / 2);
            font.drawString(chip.label, tx, ty, textCol);
        }

        // Right side of tab bar: collapse toggle + facing chip + selected projection preview
        renderRightStatusControls(g, font, mouseX, mouseY);

        // Expanded drawer body
        if (isExpanded() && bodyH > 16) {
            switch (activeTab) {
                case BLUEPRINTS:
                    BlueprintPanel.render(g, font, controller, bodyX + 3, bodyY + 3, bodyW - 6, bodyH - 5, mouseX, mouseY);
                    break;
                case PLANNER:
                    RtsPlannerLinePanel.get().renderEmbedded(g, font, controller, bodyX, bodyY, bodyW, bodyH, mouseX, mouseY);
                    break;
                default:
                    break;
            }
        }
    }

    private int cachedStationCount = 0;
    private long lastStationCountMs = 0L;

    public void renderTooltips(int drawX, int drawY) {
        // Legacy embedded commander tooltips removed — TRM-UI LiquidCommanderScreen renders its own crisp tooltips.
    }

    private void buildTabStrip(FontRenderer font) {
        tabChips.clear();
        int x = dockX + 4;
        int y = dockY + 3;
        int h = TAB_BAR_H - 6;
        boolean ultraCompact = dockW < 300;
        boolean compact = dockW < 420;
        int gap = ultraCompact ? 1 : (compact ? 2 : 3);
        int pad = ultraCompact ? 4 : (compact ? 6 : 10);

        int qSize = ProductionQueue.get().size();
        long now = System.currentTimeMillis();
        if (now - lastStationCountMs >= 250L) {
            lastStationCountMs = now;
            cachedStationCount = StationRegistry.get().getEffectiveStationCount();
        }
        int stCount = cachedStationCount;

        x = addChip(font, x, y, h, pad, DockTab.WORLD,
                RtsI18n.tr("gtnhrts.dock.tab.world", "World")) + gap;
        x = addChip(font, x, y, h, pad, DockTab.QUEUE,
                RtsI18n.tr("gtnhrts.dock.tab.queue", "Queue") + (!ultraCompact && qSize > 0 ? "(" + qSize + ")" : "")) + gap;
        x = addChip(font, x, y, h, pad, DockTab.RECIPE_TREE,
                compact ? RtsI18n.tr("gui.gtnhrts.btn.tree_short", "Tree")
                        : RtsI18n.tr("gtnhrts.dock.tab.tree", "Recipe Tree")) + gap;
        x = addChip(font, x, y, h, pad, DockTab.STATIONS,
                RtsI18n.tr("gtnhrts.dock.tab.stations", "Stations") + (compact ? "" : "(" + stCount + ")")) + gap;
        if (TinkersRecipeBridge.isAvailable()) {
            x = addChip(font, x, y, h, pad, DockTab.TINKERS,
                    RtsI18n.tr("gtnhrts.dock.tab.tinkers", "TiC")) + gap;
        }
        x = addChip(font, x, y, h, pad, DockTab.BLUEPRINTS,
                RtsI18n.tr("gtnhrts.dock.tab.blueprints", "Blueprints")) + gap;
        if (GtnhPlannerCompat.isLoaded()) {
            addChip(font, x, y, h, pad, DockTab.PLANNER,
                    RtsI18n.tr("gtnhrts.dock.tab.planner", "Planner"));
        }
    }

    private int addChip(FontRenderer font, int x, int y, int h, int pad, DockTab tab, String label) {
        int w = font.getStringWidth(label) + pad;
        if (x + w > dockX + dockW - 22) {
            return x;
        }
        tabChips.add(new TabChip(tab, label, x, y, w, h));
        return x + w;
    }

    private void renderRightStatusControls(LegacyGuiGraphics g, FontRenderer font, int mouseX, int mouseY) {
        consoleBtnW = 0;
        collapseBtnW = 0;
        facingBtnW = 0;
        clearSelBtnW = 0;

        int tabsEndX = dockX + 4;
        for (TabChip c : tabChips) {
            tabsEndX = Math.max(tabsEndX, c.x + c.w);
        }
        int minLeft = tabsEndX + 6;
        int rx = dockX + dockW - 4;
        int y = dockY + 3;
        int h = TAB_BAR_H - 6;

        // 0. Jump to TRM-UI Commander Console button
        com.gtnhrts.ui.theme.RtsTheme.Palette pal = com.gtnhrts.ui.theme.RtsTheme.resolvedPalette();
        String conLbl = dockW < 340 ? "UI" : RtsI18n.zhEn("控制台", "Console");
        int conW = font.getStringWidth(conLbl) + 10;
        if (rx - conW >= minLeft) {
            rx -= conW;
            consoleBtnX = rx;
            consoleBtnY = y;
            consoleBtnW = conW;
            consoleBtnH = h;
            boolean hover = inRect(mouseX, mouseY, consoleBtnX, consoleBtnY, conW, h);
            int cFill = hover ? pal.accentHover : pal.accent;
            com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                    consoleBtnX, consoleBtnY, conW, h, 4.0, cFill, cFill, pal.accent, 0.7f, 0f, 0f, 0f, 0f, -1f);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            int tx = consoleBtnX + Math.max(2, (conW - font.getStringWidth(conLbl)) / 2);
            font.drawString(conLbl, tx, consoleBtnY + Math.max(1, (h - font.FONT_HEIGHT) / 2), pal.onAccent());
            rx -= 3;
        }

        // 1. Expand/Collapse toggle key at far right
        if (isExpanded()) {
            String colLbl = "v";
            int cw = 16;
            if (rx - cw >= minLeft) {
                rx -= cw;
                collapseBtnX = rx;
                collapseBtnY = y;
                collapseBtnW = cw;
                collapseBtnH = h;
                boolean hover = inRect(mouseX, mouseY, collapseBtnX, collapseBtnY, cw, h);
                int fBg = hover ? pal.trmInkHover() : pal.trmGroupBg();
                com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                        collapseBtnX, collapseBtnY, cw, h, 4.0, fBg, fBg, pal.trmHairline(), 0.7f, 0f, 0f, 0f, 0f, -1f);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
                org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                font.drawString(colLbl, collapseBtnX + 5, collapseBtnY + Math.max(1, (h - font.FONT_HEIGHT) / 2), pal.ink);
                rx -= 3;
            }
        }

        // 2. Clickable Facing indicator key (opens 4-way Compass Wheel C9)
        ForgeDirection facing = ProjectionManager.get().getPlacementFacing();
        String facingLbl = ProjectionManager.facingLabel(facing);
        int fw = font.getStringWidth(facingLbl) + 10;
        if (rx - fw < minLeft) {
            // Compact 1-char compass badge when tab strip is crowded at GUI scale 4
            facingLbl = facingLbl.length() > 1 ? facingLbl.substring(facingLbl.length() - 1) : facingLbl;
            fw = font.getStringWidth(facingLbl) + 8;
        }
        if (rx - fw >= minLeft) {
            rx -= fw;
            facingBtnX = rx;
            facingBtnY = y;
            facingBtnW = fw;
            facingBtnH = h;
            boolean hover = inRect(mouseX, mouseY, facingBtnX, facingBtnY, fw, h);
            int fBg = hover ? pal.trmAccentSoft() : pal.trmGroupBg();
            com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                    facingBtnX, facingBtnY, fw, h, 4.0, fBg, fBg, hover ? pal.accent : pal.trmHairline(), 0.7f, 0f, 0f, 0f, 0f, -1f);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
            int tx = facingBtnX + Math.max(2, (fw - font.getStringWidth(facingLbl)) / 2);
            font.drawString(facingLbl, tx, facingBtnY + Math.max(1, (h - font.FONT_HEIGHT) / 2), pal.trmAccentText());
            rx -= 4;
        }

        // 3. Active selected projection item chip (with [x] clear key)
        ItemStack sel = controller != null ? controller.getSelectedItemPreview() : null;
        if (sel != null && sel.getItem() != null) {
            int xw = 14;
            if (rx - xw >= minLeft) {
                rx -= xw;
                clearSelBtnX = rx;
                clearSelBtnY = y;
                clearSelBtnW = xw;
                clearSelBtnH = h;
                boolean hover = inRect(mouseX, mouseY, clearSelBtnX, clearSelBtnY, xw, h);
                int xBg = hover ? pal.trmDanger() : com.gtnhrts.ui.theme.RtsTheme.withAlpha(pal.trmDanger(), 0.22f);
                com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                        clearSelBtnX, clearSelBtnY, xw, h, 4.0, xBg, xBg, pal.trmDanger(), 0.7f, 0f, 0f, 0f, 0f, -1f);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
                org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                font.drawString("x", clearSelBtnX + 4, clearSelBtnY + Math.max(1, (h - font.FONT_HEIGHT) / 2), hover ? 0xFFFFFFFF : pal.trmDanger());
                rx -= 3;
            }
            int availForItem = rx - minLeft;
            if (availForItem >= 24) {
                String name = controller.getSelectedItemLabel();
                if (name == null || name.isEmpty()) name = sel.getDisplayName();
                int nameMax = Math.max(0, availForItem - 22);
                String trimmed = nameMax >= 24 ? font.trimStringToWidth(name, nameMax) : "";
                int nameW = trimmed.isEmpty() ? 0 : font.getStringWidth(trimmed);
                int iconX = rx - nameW - 20;
                com.gtnhrts.ui.glass.LiquidGlassRenderer.drawSdfPanel(
                        iconX, dockY + 2, 18, 18, 4.0, pal.trmGroupBg(), pal.trmGroupBg(), pal.trmHairline(), 0.7f, 0f, 0f, 0f, 0f, -1f);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
                org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
                g.renderItem(sel, iconX + 1, dockY + 3);
                if (!trimmed.isEmpty()) {
                    font.drawString(trimmed, iconX + 20, dockY + 7, pal.trmOk());
                }
            }
        } else {
            int avail = rx - minLeft;
            if (avail >= 80) {
                String hint = RtsI18n.tr("gtnhrts.dock.pick_nei_hint", "Click NEI / Bookmarks -> Project");
                String trimmed = font.trimStringToWidth(hint, avail);
                font.drawString(trimmed, rx - font.getStringWidth(trimmed), dockY + 7, pal.muted);
            }
        }
    }

    // ======================== Input ========================

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        updateGeometry();
        if (!contains(mouseX, mouseY)) {
            return false;
        }
        // Tab strip clicks
        if (mouseY < dockY + TAB_BAR_H) {
            if (button == 0) {
                for (TabChip chip : tabChips) {
                    if (chip.contains(mouseX, mouseY)) {
                        if (chip.tab == DockTab.WORLD) {
                            collapseToWorld();
                        } else if (chip.tab == activeTab) {
                            collapseToWorld();
                        } else {
                            setActiveTab(chip.tab);
                        }
                        return true;
                    }
                }
                if (consoleBtnW > 0 && inRect(mouseX, mouseY, consoleBtnX, consoleBtnY, consoleBtnW, consoleBtnH)) {
                    if (controller != null && controller.isEnabled()) {
                        controller.setLocalCameraEnabled(false, false);
                    }
                    Minecraft.getMinecraft().displayGuiScreen(new com.gtnhrts.ui.screen.LiquidCommanderScreen());
                    return true;
                }
                if (collapseBtnW > 0 && inRect(mouseX, mouseY, collapseBtnX, collapseBtnY, collapseBtnW, collapseBtnH)) {
                    collapseToWorld();
                    return true;
                }
                if (facingBtnW > 0 && inRect(mouseX, mouseY, facingBtnX, facingBtnY, facingBtnW, facingBtnH)) {
                    if (screen != null) {
                        screen.openProjectionFacingWheel(mouseX, mouseY, null);
                    }
                    return true;
                }
                if (clearSelBtnW > 0 && inRect(mouseX, mouseY, clearSelBtnX, clearSelBtnY, clearSelBtnW, clearSelBtnH)) {
                    if (controller != null) {
                        controller.clearSelectedItem();
                    }
                    return true;
                }
            } else if (button == 1) {
                if (controller != null && controller.hasSelectedItem()) {
                    controller.clearSelectedItem();
                } else if (isExpanded()) {
                    collapseToWorld();
                }
            }
            return true;
        }

        // Expanded body clicks
        if (isExpanded()) {
            switch (activeTab) {
                case BLUEPRINTS:
                    if (button == 0) {
                        return BlueprintPanel.mouseClicked(mouseX, mouseY, bodyX + 3, bodyY + 3, bodyW - 6, bodyH - 5, controller);
                    }
                    return true;
                case PLANNER:
                    return RtsPlannerLinePanel.get().mouseClickedEmbedded(
                            mouseX, mouseY, button, controller, bodyX, bodyY, bodyW, bodyH);
                default:
                    return true;
            }
        }
        return true;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        return false;
    }

    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        updateGeometry();
        if (!contains(mouseX, mouseY)) {
            return false;
        }
        if (!isExpanded()) {
            return true;
        }
        switch (activeTab) {
            case BLUEPRINTS:
                return BlueprintPanel.mouseScrolled(mouseX, mouseY, scrollY, bodyX + 3, bodyY + 3, bodyW - 6, bodyH - 5, controller);
            case PLANNER:
                return RtsPlannerLinePanel.get().mouseScrolledEmbedded(
                        mouseX, mouseY, scrollY, bodyX, bodyY, bodyW, bodyH);
            default:
                return true;
        }
    }

    public boolean keyPressed(int keyCode, int scanCode) {
        if (activeTab == DockTab.BLUEPRINTS) {
            return BlueprintPanel.keyPressed(keyCode, scanCode, controller);
        }
        return false;
    }

    public boolean charTyped(char codePoint) {
        if (activeTab == DockTab.BLUEPRINTS) {
            return BlueprintPanel.charTyped(codePoint, controller);
        }
        return false;
    }

    private static void drawBorder(int x, int y, int w, int h, int color) {
        Gui.drawRect(x, y, x + w, y + 1, color);
        Gui.drawRect(x, y + h - 1, x + w, y + h, color);
        Gui.drawRect(x, y, x + 1, y + h, color);
        Gui.drawRect(x + w - 1, y, x + w, y + h, color);
    }

    private static boolean inRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }
}
