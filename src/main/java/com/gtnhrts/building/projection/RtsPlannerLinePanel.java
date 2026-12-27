package com.gtnhrts.building.projection;

import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.gtnhrts.building.topdown.platform.registry.RtsRegistries;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.planner.PlannerTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 集成在 RTS 建造界面内的 GTNH Planner 生产线与合规虚影投影控制坞面板。
 *
 * <p>支持玩家：</p>
 * <ul>
 *   <li>浏览当前激活（或任意已打开）GTNH Planner 流程图中设计的所有机器</li>
 *   <li>点击任意机器即可选中并进行虚影投影放置（按 R 键旋转朝向）</li>
 *   <li>切换“整线印章模式”，一键预览并成批放下整条生产线</li>
 *   <li>控制合规自动建造队列（开关自动合成+建造、重试失败项、清空全部虚影）</li>
 * </ul>
 */
public final class RtsPlannerLinePanel {
    private static final RtsPlannerLinePanel INSTANCE = new RtsPlannerLinePanel();

    private static final int PANEL_X = 8;
    private static final int PANEL_W = 216;
    private static final int HEADER_H = 20;
    private static final int TOOLBAR_H = 38;
    private static final int FOOTER_H = 42;
    private static final int ROW_H = 24;

    private static final long STATS_CACHE_TTL_MS = 250L;

    private boolean open = true;
    private int selectedPlanIndex = -1;
    private GtnhPlannerCompat.PlannerLineSnapshot snapshot;
    private List<String> planNames = Collections.emptyList();
    private long lastRefreshMs;
    private int scrollOffset;
    private int hoveredRow = -1;
    private int lastCols = 1;
    private int lastVisibleRows = 4;

    // 按 250ms 节流刷新每行的库存数与已投影数量（消除每帧多达 120,000 次的 ItemKey.matches 调用！）
    private long lastStatsRefreshMs;
    private GtnhPlannerCompat.PlannerLineSnapshot cachedStatsSnapshot;
    private int[] rowStock = new int[0];
    private int[] rowQueued = new int[0];
    private int cachedPending;
    private int cachedFailed;

    /** 纯 Java 无头安全的单列/双列滚动与列宽计算逻辑（零 MC/LWJGL 引用）。 */
    public static final class ScrollMath {
        private ScrollMath() {}

        public static int computeTotalVisualRows(int itemCount, int cols) {
            if (itemCount <= 0) return 0;
            int c = Math.max(1, cols);
            return (itemCount + c - 1) / c;
        }

        public static int computeMaxScroll(int itemCount, int cols, int visibleRows) {
            int totalVisualRows = computeTotalVisualRows(itemCount, cols);
            return Math.max(0, totalVisualRows - Math.max(1, visibleRows));
        }

        public static int clampScrollOffset(int scrollOffset, int itemCount, int cols, int visibleRows) {
            int max = computeMaxScroll(itemCount, cols, visibleRows);
            return Math.max(0, Math.min(scrollOffset, max));
        }

        /**
         * 计算内嵌规划器坞站列表中每列的可用宽度：当 {@code maxRowScroll > 0} 出现滚动条时，
         * 从右侧减去 {@code scrollbarW + 4}，使右列点击热区与实际渲染单元格 1:1 严丝合缝。
         */
        public static int computeEmbeddedColWidth(int listW, int cols, int maxRowScroll, int scrollbarW) {
            int c = Math.max(1, cols);
            int innerW = maxRowScroll > 0 ? (listW - 2 - (scrollbarW + 4)) : (listW - 4);
            return Math.max(24, (innerW - (c - 1) * 4) / c);
        }
    }

    private RtsPlannerLinePanel() {}

    public static RtsPlannerLinePanel get() {
        return INSTANCE;
    }

    public boolean isOpen() {
        return open;
    }

    public void setOpen(boolean open) {
        this.open = open;
        if (open) {
            refreshNow();
        }
    }

    public void toggleOpen() {
        setOpen(!open);
    }

    public GtnhPlannerCompat.PlannerLineSnapshot getSnapshot() {
        return snapshot;
    }

    public void refreshNow() {
        this.lastRefreshMs = System.currentTimeMillis();
        this.lastStatsRefreshMs = 0L;
        if (!GtnhPlannerCompat.isLoaded()) {
            this.planNames = Collections.emptyList();
            this.snapshot = null;
            return;
        }
        this.planNames = GtnhPlannerCompat.listPlanNames();
        if (selectedPlanIndex >= this.planNames.size()) {
            selectedPlanIndex = -1;
        }
        this.snapshot = GtnhPlannerCompat.readProductionLine(selectedPlanIndex);
        if (this.snapshot != null && selectedPlanIndex < 0) {
            selectedPlanIndex = this.snapshot.graphIndex;
        }
        clampScroll();
    }

    private void refreshIfStale() {
        long now = System.currentTimeMillis();
        if (now - lastRefreshMs >= 1500L) {
            refreshNow();
        }
    }

    private void invalidateStatsCache() {
        this.lastStatsRefreshMs = 0L;
    }

    private void refreshStatsIfNeeded(Minecraft mc, List<GtnhPlannerCompat.PlannedMachine> machines) {
        int n = machines != null ? machines.size() : 0;
        long now = System.currentTimeMillis();
        if (cachedStatsSnapshot == snapshot
                && rowStock.length == n
                && rowQueued.length == n
                && (now - lastStatsRefreshMs) < STATS_CACHE_TTL_MS) {
            return;
        }
        lastStatsRefreshMs = now;
        cachedStatsSnapshot = snapshot;
        cachedPending = ProjectionManager.get().countPendingOrActive();
        cachedFailed = ProjectionManager.get().countFailed();
        if (rowStock.length != n) {
            rowStock = new int[n];
            rowQueued = new int[n];
        }
        if (n == 0) return;
        Map<ItemKey, Integer> totalStock = (mc != null && mc.thePlayer != null)
                ? StationRegistry.get().getAvailableStockReadOnly(mc.thePlayer.inventory, mc.theWorld)
                : Collections.<ItemKey, Integer>emptyMap();
        for (int i = 0; i < n; i++) {
            GtnhPlannerCompat.PlannedMachine m = machines.get(i);
            rowStock[i] = countStock(totalStock, m.itemKey);
            rowQueued[i] = ProjectionManager.get().countQueuedFor(m.itemKey);
        }
    }

    // =========================================================================
    //  几何布局辅助方法
    // =========================================================================

    private int panelY(int topBarBottomY) {
        return topBarBottomY + 6;
    }

    private int panelH(int topBarBottomY, int bottomPanelTopY) {
        int avail = bottomPanelTopY - panelY(topBarBottomY) - 6;
        return Math.max(130, Math.min(340, avail));
    }

    public boolean contains(double mouseX, double mouseY, int topBarBottomY, int bottomPanelTopY) {
        if (!open) return false;
        int py = panelY(topBarBottomY);
        int ph = panelH(topBarBottomY, bottomPanelTopY);
        return mouseX >= PANEL_X && mouseX < PANEL_X + PANEL_W
                && mouseY >= py && mouseY < py + ph;
    }

    // =========================================================================
    //  渲染逻辑
    // =========================================================================

    public void render(LegacyGuiGraphics g, FontRenderer font, ClientRtsController controller,
                       int topBarBottomY, int bottomPanelTopY, int mouseX, int mouseY) {
        if (!open) return;
        refreshIfStale();

        int px = PANEL_X;
        int py = panelY(topBarBottomY);
        int pw = PANEL_W;
        int ph = panelH(topBarBottomY, bottomPanelTopY);

        var p = CommanderSkin.palette();
        CommanderSkin.window(p, px, py, pw, ph, HEADER_H);
        String title = RtsI18n.tr("gtnhrts.planner_dock.title", "GTNH Planner Line");
        g.drawString(font, trimText(font, title, pw - 44), px + 6, py + 6, p.trmAccentText(), false);

        // 标题栏右侧的刷新与关闭按钮
        int closeX = px + pw - 16;
        int refreshX = closeX - 18;
        drawActionIcon(p, refreshX, py + 3, 15, 14, RtsIcons.Icon.REFRESH, mouseX, mouseY);
        drawActionIcon(p, closeX, py + 3, 14, 14, RtsIcons.Icon.CLOSE, mouseX, mouseY);

        // 工具栏：流程图选择器 + 整线印章摆放 + 导入产出物
        int ty = py + HEADER_H + 3;
        String planLabel;
        if (!GtnhPlannerCompat.isLoaded()) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.not_loaded", "GTNH Planner not installed");
        } else if (snapshot == null) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.no_plan", "No active plan");
        } else {
            planLabel = snapshot.planName + " (" + snapshot.totalMachineCount + ")";
        }

        int prevX = px + 6;
        int nextX = px + pw - 20;
        drawActionIcon(p, prevX, ty, 14, 14, RtsIcons.Icon.CHEVRON_LEFT, mouseX, mouseY);
        drawActionIcon(p, nextX, ty, 14, 14, RtsIcons.Icon.CHEVRON_RIGHT, mouseX, mouseY);
        String trimmedPlan = trimText(font, planLabel, nextX - (prevX + 18));
        g.drawString(font, trimmedPlan, prevX + 18, ty + 3, p.ink, false);

        // 第二操作行：[导入合成队列]（占满整行宽度；点击下方列表机器用于单机投影选择）
        int actY = ty + 18;
        int fullW = pw - 12;
        String queueText = RtsI18n.tr("gtnhrts.planner_dock.import_queue", "Import Outputs");
        drawMiniBtn(g, font, p, px + 6, actY, fullW, 15, queueText,
                Key.PRIMARY, mouseX, mouseY);

        // 可滚动的机器列表区
        int listY = py + HEADER_H + TOOLBAR_H + 2;
        int listH = Math.max(24, ph - HEADER_H - TOOLBAR_H - FOOTER_H - 4);
        CommanderSkin.section(p, px + 4, listY, pw - 8, listH);

        hoveredRow = -1;
        List<GtnhPlannerCompat.PlannedMachine> machines = snapshot != null
                ? snapshot.aggregatedMachines : Collections.emptyList();
        Minecraft mc = Minecraft.getMinecraft();
        int visibleRows = Math.max(1, listH / ROW_H);
        lastCols = 1;
        lastVisibleRows = visibleRows;
        clampScroll();
        refreshStatsIfNeeded(mc, machines);

        if (machines.isEmpty()) {
            String emptyMsg = GtnhPlannerCompat.isLoaded()
                    ? RtsI18n.tr("gtnhrts.planner_dock.empty_plan", "Design a line in GTNH Planner first")
                    : RtsI18n.tr("gtnhrts.planner_dock.not_loaded", "GTNH Planner not installed");
            g.drawString(font, trimText(font, emptyMsg, pw - 18), px + 10, listY + 10, p.muted, false);
        } else {
            ItemStack selectedPreview = controller != null ? controller.getSelectedItemPreview() : null;
            int start = scrollOffset;
            int end = Math.min(machines.size(), start + visibleRows);

            for (int i = start; i < end; i++) {
                GtnhPlannerCompat.PlannedMachine m = machines.get(i);
                int ry = listY + 1 + (i - start) * ROW_H;
                boolean hover = inRect(mouseX, mouseY, px + 5, ry, pw - 10, ROW_H - 1);
                if (hover) hoveredRow = i;

                boolean selected = selectedPreview != null && m.machineStack != null
                        && selectedPreview.getItem() == m.machineStack.getItem()
                        && selectedPreview.getItemDamage() == m.machineStack.getItemDamage();

                CommanderSkin.tile(p, px + 5, ry, pw - 10, ROW_H - 1, hover, selected);
                CommanderSkin.inventorySlot(p, px + 7, ry + 2, 18, 18, hover, selected, false);
                if (m.machineStack != null) {
                    g.renderItem(m.machineStack, px + 8, ry + 3);
                }

                int queued = i < rowQueued.length ? rowQueued[i] : 0;
                int stock = i < rowStock.length ? rowStock[i] : 0;

                String tierPrefix = (m.tier != null && !m.tier.isEmpty()) ? ("[" + m.tier + "] ") : "";
                String circuitSuffix = m.circuitNumber > 0 ? (" #" + m.circuitNumber) : "";
                String nameLine = trimText(font, tierPrefix + m.displayName + circuitSuffix, pw - 36);
                g.drawString(font, nameLine, px + 28, ry + 2, selected ? p.trmAccentText() : p.ink, false);

                String subLine = RtsI18n.trf("gtnhrts.planner_dock.row_stats",
                        "Need:%d  Proj:%d  Stock:%d", m.requiredCount, queued, stock);
                int subColor = stockColor(p, m.requiredCount, queued, stock);
                g.drawString(font, trimText(font, subLine, pw - 36), px + 28, ry + 13, subColor, false);
            }
        }

        // 底部状态栏：投影队列统计摘要 + 自动建造开关 + 重试失败 + 清空虚影
        int fy = py + ph - FOOTER_H;
        CommanderSkin.divider(p, px + 5, fy, pw - 10, true);
        int pending = cachedPending;
        int failed = cachedFailed;
        String summary = RtsI18n.trf("gtnhrts.planner_dock.proj_summary",
                "Projections: %d active, %d failed", pending, failed);
        g.drawString(font, trimText(font, summary, pw - 12), px + 6, fy + 4,
                failed > 0 ? p.trmDanger() : p.trmAccentText(), false);

        int btnY = fy + 18;
        boolean autoOn = ProjectionManager.get().isAutoBuildEnabled();
        String autoTxt = autoOn
                ? RtsI18n.tr("gtnhrts.planner_dock.auto_on", "Auto:ON")
                : RtsI18n.tr("gtnhrts.planner_dock.auto_off", "Auto:OFF");
        int b1W = 68;
        int b2W = 64;
        int b3W = pw - 16 - b1W - b2W - 8;
        drawMiniBtn(g, font, p, px + 6, btnY, b1W, 18, autoTxt,
                autoOn ? Key.PRIMARY : Key.NORMAL, mouseX, mouseY);

        String retryTxt = RtsI18n.tr("gtnhrts.planner_dock.retry", "Retry");
        drawMiniBtn(g, font, p, px + 6 + b1W + 4, btnY, b2W, 18, retryTxt,
                Key.NORMAL, mouseX, mouseY);

        String clearTxt = RtsI18n.tr("gtnhrts.planner_dock.clear", "Clear");
        drawMiniBtn(g, font, p, px + 6 + b1W + 4 + b2W + 4, btnY, b3W, 18, clearTxt,
                Key.DANGER, mouseX, mouseY);
    }

    // =========================================================================
    //  内嵌式底坞渲染与输入处理（位于 UnifiedCommandDock 的 PLANNER 标签页内）
    // =========================================================================

    public void renderEmbedded(LegacyGuiGraphics g, FontRenderer font, ClientRtsController controller,
                               int px, int py, int pw, int ph, int mouseX, int mouseY) {
        refreshIfStale();
        if (pw < 120 || ph < 60) return;

        var p = CommanderSkin.palette();
        int barH = 20;
        CommanderSkin.panel(p, px, py, pw, ph);
        CommanderSkin.divider(p, px + 4, py + barH - 1, pw - 8, true);

        int btnY = py + 3;
        int prevX = px + 4;
        drawActionIcon(p, prevX, btnY, 14, 14, RtsIcons.Icon.CHEVRON_LEFT, mouseX, mouseY);

        String importLbl = RtsI18n.tr("gtnhrts.planner_dock.import_queue", "Import Outputs");
        int importW = Math.min(110, font.getStringWidth(importLbl) + 10);
        int importX = px + pw - importW - 4;
        drawMiniBtn(g, font, p, importX, btnY, importW, 14, importLbl,
                Key.PRIMARY, mouseX, mouseY);

        int refreshX = importX - 18;
        drawActionIcon(p, refreshX, btnY, 15, 14, RtsIcons.Icon.REFRESH, mouseX, mouseY);

        int nextX = refreshX - 18;
        drawActionIcon(p, nextX, btnY, 14, 14, RtsIcons.Icon.CHEVRON_RIGHT, mouseX, mouseY);

        String planLabel;
        if (!GtnhPlannerCompat.isLoaded()) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.not_loaded", "GTNH Planner not installed");
        } else if (snapshot == null) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.no_plan", "No active plan");
        } else {
            planLabel = snapshot.planName + " (" + snapshot.totalMachineCount + ")";
        }
        g.drawString(font, trimText(font, planLabel, Math.max(30, nextX - (prevX + 18))),
                prevX + 18, py + 6, p.ink, false);

        // 保留电压标签及网格列宽，沿用原来的点击区域。
        int footH = 24;
        int listY = py + barH + 3;
        int listH = Math.max(24, ph - barH - footH - 6);
        int listX = px + 4;
        int listW = pw - 8;
        CommanderSkin.section(p, listX, listY, listW, listH);

        List<GtnhPlannerCompat.PlannedMachine> machines = snapshot != null
                ? snapshot.aggregatedMachines : Collections.emptyList();
        Minecraft mc = Minecraft.getMinecraft();
        int cols = listW >= 340 ? 2 : 1;
        int visibleRows = Math.max(1, (listH - 4) / ROW_H);
        lastCols = cols;
        lastVisibleRows = visibleRows;
        clampScroll();
        refreshStatsIfNeeded(mc, machines);

        if (machines.isEmpty()) {
            String emptyMsg = GtnhPlannerCompat.isLoaded()
                    ? RtsI18n.tr("gtnhrts.planner_dock.empty_plan", "Design a line in GTNH Planner first")
                    : RtsI18n.tr("gtnhrts.planner_dock.not_loaded", "GTNH Planner not installed");
            g.drawString(font, trimText(font, emptyMsg, listW - 12), listX + 8, listY + 10, p.muted, false);
        } else {
            ItemStack selectedPreview = controller != null ? controller.getSelectedItemPreview() : null;
            int totalRows = ScrollMath.computeTotalVisualRows(machines.size(), cols);
            int maxRowScroll = ScrollMath.computeMaxScroll(machines.size(), cols, visibleRows);
            int colW = ScrollMath.computeEmbeddedColWidth(listW, cols, maxRowScroll, PlannerTheme.SCROLLBAR_W);
            int startRow = scrollOffset;
            int endRow = Math.min(totalRows, startRow + visibleRows);

            for (int r = startRow; r < endRow; r++) {
                int ry = listY + 2 + (r - startRow) * ROW_H;
                for (int c = 0; c < cols; c++) {
                    int idx = r * cols + c;
                    if (idx >= machines.size()) break;
                    GtnhPlannerCompat.PlannedMachine m = machines.get(idx);
                    int cx = listX + 2 + c * (colW + 4);
                    boolean hover = inRect(mouseX, mouseY, cx, ry, colW, ROW_H - 2);
                    boolean selected = selectedPreview != null && m.machineStack != null
                            && selectedPreview.getItem() == m.machineStack.getItem()
                            && selectedPreview.getItemDamage() == m.machineStack.getItemDamage();
                    CommanderSkin.tile(p, cx, ry, colW, ROW_H - 2, hover, selected);
                    CommanderSkin.inventorySlot(p, cx + 3, ry + 2, 18, 18, hover, selected, false);
                    if (m.machineStack != null) {
                        g.renderItem(m.machineStack, cx + 4, ry + 3);
                    }
                    int queued = idx < rowQueued.length ? rowQueued[idx] : 0;
                    int stock = idx < rowStock.length ? rowStock[idx] : 0;
                    int tx = cx + 23;
                    if (m.tier != null && !m.tier.isEmpty()) {
                        tx += PlannerTheme.drawTierChipByName(font, m.tier, tx, ry + 2) + 3;
                    }
                    String circuitSuffix = m.circuitNumber > 0 ? (" #" + m.circuitNumber) : "";
                    String nameLine = trimText(font, m.displayName + circuitSuffix, Math.max(20, cx + colW - tx - 3));
                    g.drawString(font, nameLine, tx, ry + 3,
                            selected ? p.trmAccentText() : p.ink, false);

                    String subLine = RtsI18n.trf("gtnhrts.planner_dock.row_stats",
                            "Need:%d  Proj:%d  Stock:%d", m.requiredCount, queued, stock);
                    int subColor = stockColor(p, m.requiredCount, queued, stock);
                    g.drawString(font, trimText(font, subLine, colW - 26), cx + 23, ry + 13, subColor, false);
                }
            }
            int scrollX = listX + listW - PlannerTheme.SCROLLBAR_W - 1;
            PlannerTheme.drawScrollBar(p, scrollX, listY + 2, listH - 4, startRow, maxRowScroll,
                    visibleRows, totalRows, inRect(mouseX, mouseY, scrollX, listY + 2, PlannerTheme.SCROLLBAR_W, listH - 4));
        }

        int fy = py + ph - footH;
        CommanderSkin.divider(p, px + 4, fy, pw - 8, true);
        int pending = cachedPending;
        int failed = cachedFailed;
        boolean autoOn = ProjectionManager.get().isAutoBuildEnabled();

        int fBtnY = fy + 4;
        String clearTxt = RtsI18n.tr("gtnhrts.planner_dock.clear", "Clear");
        int b3W = Math.max(38, font.getStringWidth(clearTxt) + 10);
        int b3X = px + pw - b3W - 4;
        drawMiniBtn(g, font, p, b3X, fBtnY, b3W, 16, clearTxt,
                Key.DANGER, mouseX, mouseY);

        String retryTxt = RtsI18n.tr("gtnhrts.planner_dock.retry", "Retry");
        int b2W = Math.max(38, font.getStringWidth(retryTxt) + 10);
        int b2X = b3X - b2W - 4;
        drawMiniBtn(g, font, p, b2X, fBtnY, b2W, 16, retryTxt,
                Key.NORMAL, mouseX, mouseY);

        String autoTxt = autoOn
                ? RtsI18n.tr("gtnhrts.planner_dock.auto_on", "Auto:ON")
                : RtsI18n.tr("gtnhrts.planner_dock.auto_off", "Auto:OFF");
        int b1W = Math.max(54, font.getStringWidth(autoTxt) + 10);
        int b1X = b2X - b1W - 4;
        drawMiniBtn(g, font, p, b1X, fBtnY, b1W, 16, autoTxt,
                autoOn ? Key.PRIMARY : Key.NORMAL, mouseX, mouseY);

        String summary = RtsI18n.trf("gtnhrts.planner_dock.proj_summary",
                "Projections: %d active, %d failed", pending, failed);
        g.drawString(font, trimText(font, summary, Math.max(40, b1X - px - 10)),
                px + 6, fy + 8,
                failed > 0 ? p.trmDanger() : p.trmAccentText(), false);
    }

    public boolean mouseClickedEmbedded(double mouseX, double mouseY, int button, ClientRtsController controller,
                                        int px, int py, int pw, int ph) {
        if (!inRect(mouseX, mouseY, px, py, pw, ph)) return false;
        if (button != 0) return true;

        Minecraft mc = Minecraft.getMinecraft();
        FontRenderer font = mc != null ? mc.fontRenderer : null;
        if (font == null) return true;

        int barH = 20;
        int btnY = py + 3;
        int prevX = px + 4;
        String importLbl = RtsI18n.tr("gtnhrts.planner_dock.import_queue", "Import Outputs");
        int importW = Math.min(110, font.getStringWidth(importLbl) + 10);
        int importX = px + pw - importW - 4;
        int refreshX = importX - 18;
        int nextX = refreshX - 18;

        if (inRect(mouseX, mouseY, prevX, btnY, 14, 14) && !planNames.isEmpty()) {
            selectedPlanIndex = Math.floorMod((selectedPlanIndex < 0 ? 0 : selectedPlanIndex) - 1, planNames.size());
            scrollOffset = 0;
            refreshNow();
            return true;
        }
        if (inRect(mouseX, mouseY, nextX, btnY, 14, 14) && !planNames.isEmpty()) {
            selectedPlanIndex = Math.floorMod((selectedPlanIndex < 0 ? 0 : selectedPlanIndex) + 1, planNames.size());
            scrollOffset = 0;
            refreshNow();
            return true;
        }
        if (inRect(mouseX, mouseY, refreshX, btnY, 15, 14)) {
            GtnhPlannerCompat.invalidateCache();
            refreshNow();
            return true;
        }
        if (inRect(mouseX, mouseY, importX, btnY, importW, 14)) {
            int imported = GtnhPlannerCompat.importActiveGraphToQueue();
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.planner_imported",
                    "[GTNH-RTS] Imported %d target item(s) from GTNH Planner into production queue", imported));
            return true;
        }

        // 机器列表网格点击命中处理
        int footH = 24;
        int listY = py + barH + 3;
        int listH = Math.max(24, ph - barH - footH - 6);
        int listX = px + 4;
        int listW = pw - 8;
        if (snapshot != null && !snapshot.isEmpty() && inRect(mouseX, mouseY, listX, listY, listW, listH)) {
            int count = snapshot.aggregatedMachines.size();
            int cols = listW >= 340 ? 2 : 1;
            int visibleRows = Math.max(1, (listH - 4) / ROW_H);
            lastCols = cols;
            lastVisibleRows = visibleRows;
            clampScroll();
            int maxRowScroll = ScrollMath.computeMaxScroll(count, cols, visibleRows);
            int usableRight = maxRowScroll > 0
                    ? (listX + listW - (PlannerTheme.SCROLLBAR_W + 4))
                    : (listX + listW - 2);
            if (maxRowScroll > 0 && mouseX >= usableRight) {
                double frac = Math.max(0.0, Math.min(1.0, (mouseY - (listY + 2)) / Math.max(1.0, listH - 4)));
                scrollOffset = ScrollMath.clampScrollOffset((int) Math.round(frac * maxRowScroll), count, cols, visibleRows);
                return true;
            }
            int colW = ScrollMath.computeEmbeddedColWidth(listW, cols, maxRowScroll, PlannerTheme.SCROLLBAR_W);
            int relRow = (int) Math.floor((mouseY - (listY + 2)) / ROW_H);
            int col = Math.max(0, Math.min(cols - 1, (int) Math.floor((mouseX - (listX + 2)) / Math.max(1.0, colW + 4))));
            int cx = listX + 2 + col * (colW + 4);
            if (relRow >= 0 && relRow < visibleRows && mouseX >= cx && mouseX < cx + colW) {
                int idx = (scrollOffset + relRow) * cols + col;
                if (idx >= 0 && idx < count) {
                    selectMachineForProjection(controller, snapshot.aggregatedMachines.get(idx));
                    return true;
                }
            }
            return true;
        }

        // 底部栏按钮点击处理
        int fy = py + ph - footH;
        int fBtnY = fy + 4;
        String clearTxt = RtsI18n.tr("gtnhrts.planner_dock.clear", "Clear");
        int b3W = Math.max(38, font.getStringWidth(clearTxt) + 10);
        int b3X = px + pw - b3W - 4;
        String retryTxt = RtsI18n.tr("gtnhrts.planner_dock.retry", "Retry");
        int b2W = Math.max(38, font.getStringWidth(retryTxt) + 10);
        int b2X = b3X - b2W - 4;
        boolean autoOn = ProjectionManager.get().isAutoBuildEnabled();
        String autoTxt = autoOn
                ? RtsI18n.tr("gtnhrts.planner_dock.auto_on", "Auto:ON")
                : RtsI18n.tr("gtnhrts.planner_dock.auto_off", "Auto:OFF");
        int b1W = Math.max(54, font.getStringWidth(autoTxt) + 10);
        int b1X = b2X - b1W - 4;

        if (inRect(mouseX, mouseY, b1X, fBtnY, b1W, 16)) {
            boolean next = ProjectionManager.get().toggleAutoBuild();
            invalidateStatsCache();
            ProjectionManager.postHudToast(RtsI18n.tr(
                    next ? "chat.gtnhrts.projection.auto_enabled" : "chat.gtnhrts.projection.auto_paused",
                    next ? "[GTNH-RTS] Auto-build projections: ON" : "[GTNH-RTS] Auto-build projections: PAUSED"));
            return true;
        }
        if (inRect(mouseX, mouseY, b2X, fBtnY, b2W, 16)) {
            int retried = ProjectionManager.get().retryFailed();
            invalidateStatsCache();
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.retried", "[GTNH-RTS] Reset %d failed projection(s) to retry", retried));
            return true;
        }
        if (inRect(mouseX, mouseY, b3X, fBtnY, b3W, 16)) {
            int count = ProjectionManager.get().size();
            ProjectionManager.get().clearAll();
            invalidateStatsCache();
            TaskManager.get().stopAll(false);
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.cleared", "[GTNH-RTS] Cleared %d ghost projection(s)", count));
            return true;
        }
        return true;
    }

    public boolean mouseScrolledEmbedded(double mouseX, double mouseY, double scrollY,
                                         int px, int py, int pw, int ph) {
        if (!inRect(mouseX, mouseY, px, py, pw, ph)) return false;
        int barH = 20;
        int footH = 24;
        int listH = Math.max(24, ph - barH - footH - 6);
        int listW = pw - 8;
        lastCols = listW >= 340 ? 2 : 1;
        lastVisibleRows = Math.max(1, (listH - 4) / ROW_H);
        if (scrollY > 0.0D) {
            scrollOffset = Math.max(0, scrollOffset - 1);
        } else if (scrollY < 0.0D) {
            scrollOffset++;
        }
        clampScroll();
        return true;
    }

    // =========================================================================
    //  独立面板输入处理
    // =========================================================================

    public boolean mouseClicked(double mouseX, double mouseY, int button, ClientRtsController controller,
                                int topBarBottomY, int bottomPanelTopY) {
        if (!open || !contains(mouseX, mouseY, topBarBottomY, bottomPanelTopY)) {
            return false;
        }
        if (button != 0) {
            return true;
        }

        int px = PANEL_X;
        int py = panelY(topBarBottomY);
        int pw = PANEL_W;
        int ph = panelH(topBarBottomY, bottomPanelTopY);

        // 顶部标题栏按钮控制
        int closeX = px + pw - 16;
        int refreshX = closeX - 18;
        if (inRect(mouseX, mouseY, closeX, py + 3, 14, 14)) {
            this.open = false;
            return true;
        }
        if (inRect(mouseX, mouseY, refreshX, py + 3, 15, 14)) {
            GtnhPlannerCompat.invalidateCache();
            refreshNow();
            return true;
        }

        // 流程图方案切换按钮
        int ty = py + HEADER_H + 3;
        int prevX = px + 6;
        int nextX = px + pw - 20;
        if (inRect(mouseX, mouseY, prevX, ty, 14, 14) && !planNames.isEmpty()) {
            selectedPlanIndex = Math.floorMod((selectedPlanIndex < 0 ? 0 : selectedPlanIndex) - 1, planNames.size());
            scrollOffset = 0;
            refreshNow();
            return true;
        }
        if (inRect(mouseX, mouseY, nextX, ty, 14, 14) && !planNames.isEmpty()) {
            selectedPlanIndex = Math.floorMod((selectedPlanIndex < 0 ? 0 : selectedPlanIndex) + 1, planNames.size());
            scrollOffset = 0;
            refreshNow();
            return true;
        }

        // 第二操作行：将最终产物导入自动合成队列
        int actY = ty + 18;
        int fullW = pw - 12;
        if (inRect(mouseX, mouseY, px + 6, actY, fullW, 15)) {
            int imported = GtnhPlannerCompat.importActiveGraphToQueue();
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.planner_imported",
                    "[GTNH-RTS] Imported %d target item(s) from GTNH Planner into production queue", imported));
            return true;
        }

        // 点击机器列表项 -> 选中对应机器进行虚影投影放置！
        int listY = py + HEADER_H + TOOLBAR_H + 2;
        int listH = Math.max(24, ph - HEADER_H - TOOLBAR_H - FOOTER_H - 4);
        if (snapshot != null && !snapshot.isEmpty()
                && inRect(mouseX, mouseY, px + 5, listY, pw - 10, listH)) {
            lastCols = 1;
            lastVisibleRows = Math.max(1, listH / ROW_H);
            clampScroll();
            int relRow = (int) ((mouseY - (listY + 1)) / ROW_H);
            int idx = scrollOffset + relRow;
            if (idx >= 0 && idx < snapshot.aggregatedMachines.size()) {
                GtnhPlannerCompat.PlannedMachine m = snapshot.aggregatedMachines.get(idx);
                selectMachineForProjection(controller, m);
                return true;
            }
        }

        // 底部状态栏按钮点击处理
        int fy = py + ph - FOOTER_H;
        int btnY = fy + 18;
        int b1W = 68;
        int b2W = 64;
        int b3W = pw - 16 - b1W - b2W - 8;
        if (inRect(mouseX, mouseY, px + 6, btnY, b1W, 18)) {
            boolean next = ProjectionManager.get().toggleAutoBuild();
            invalidateStatsCache();
            ProjectionManager.postHudToast(RtsI18n.tr(
                    next ? "chat.gtnhrts.projection.auto_enabled" : "chat.gtnhrts.projection.auto_paused",
                    next ? "[GTNH-RTS] Auto-build projections: ON" : "[GTNH-RTS] Auto-build projections: PAUSED"));
            return true;
        }
        if (inRect(mouseX, mouseY, px + 6 + b1W + 4, btnY, b2W, 18)) {
            int retried = ProjectionManager.get().retryFailed();
            invalidateStatsCache();
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.retried", "[GTNH-RTS] Reset %d failed projection(s) to retry", retried));
            return true;
        }
        if (inRect(mouseX, mouseY, px + 6 + b1W + 4 + b2W + 4, btnY, b3W, 18)) {
            int count = ProjectionManager.get().size();
            ProjectionManager.get().clearAll();
            invalidateStatsCache();
            TaskManager.get().stopAll(false);
            ProjectionManager.postHudToast(RtsI18n.trf(
                    "chat.gtnhrts.projection.cleared", "[GTNH-RTS] Cleared %d ghost projection(s)", count));
            return true;
        }

        return true;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY,
                                 int topBarBottomY, int bottomPanelTopY) {
        if (!open || !contains(mouseX, mouseY, topBarBottomY, bottomPanelTopY)) {
            return false;
        }
        int ph = panelH(topBarBottomY, bottomPanelTopY);
        int listH = Math.max(24, ph - HEADER_H - TOOLBAR_H - FOOTER_H - 4);
        lastCols = 1;
        lastVisibleRows = Math.max(1, listH / ROW_H);
        if (scrollY > 0.0D) {
            scrollOffset = Math.max(0, scrollOffset - 1);
        } else if (scrollY < 0.0D) {
            scrollOffset++;
        }
        clampScroll();
        return true;
    }

    private void selectMachineForProjection(ClientRtsController controller, GtnhPlannerCompat.PlannedMachine m) {
        if (controller == null || m == null || m.machineStack == null) return;
        ResourceLocation id = RtsRegistries.ITEMS.getNameForObject(m.machineStack.getItem());
        String itemId = id != null ? id.toString() : "";
        controller.selectItemForPlacement(itemId, m.displayName, m.machineStack.copy());
    }

    private void clampScroll() {
        int count = snapshot == null ? 0 : snapshot.aggregatedMachines.size();
        scrollOffset = ScrollMath.clampScrollOffset(scrollOffset, count, lastCols, lastVisibleRows);
    }

    private static int countStock(Map<ItemKey, Integer> stock, ItemKey key) {
        if (stock == null || key == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getValue() > 0 && e.getKey().matches(key)) {
                sum += e.getValue();
            }
        }
        return sum;
    }

    private static int stockColor(Palette p, int needed, int queued, int stock) {
        return stock >= needed ? p.trmOk() : queued > 0 ? p.trmAccentText() : p.trmWarn();
    }

    private enum Key { NORMAL, PRIMARY, DANGER }

    private static void drawActionIcon(Palette p, int x, int y, int w, int h, RtsIcons.Icon icon, int mx, int my) {
        boolean hovered = inRect(mx, my, x, y, w, h);
        CommanderSkin.iconButton(p, x, y, w, h, hovered, false, true);
        RtsIcons.draw(icon, x + w / 2d, y + h / 2d, Math.min(w, h) - 2, hovered ? p.trmAccentText() : p.ink);
    }

    private static void drawMiniBtn(LegacyGuiGraphics g, FontRenderer font, Palette p,
                                    int x, int y, int w, int h, String label, Key key, int mx, int my) {
        boolean hovered = inRect(mx, my, x, y, w, h);
        switch (key) {
            case PRIMARY -> CommanderSkin.primary(p, x, y, w, h, hovered);
            case NORMAL -> CommanderSkin.outline(p, x, y, w, h, hovered);
            case DANGER -> CommanderSkin.danger(p, x, y, w, h, hovered, true);
        }
        String text = trimText(font, label, w - 6);
        int tx = x + Math.max(2, (w - font.getStringWidth(text)) / 2);
        int ty = y + Math.max(1, (h - font.FONT_HEIGHT) / 2);
        g.drawString(font, text, tx, ty, key == Key.DANGER ? p.trmDanger() : CommanderSkin.buttonInk(true), false);
    }

    private static boolean inRect(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private static String trimText(FontRenderer font, String text, int maxW) {
        if (text == null || maxW <= 4) return "";
        if (font.getStringWidth(text) <= maxW) return text;
        String dots = "..";
        int limit = Math.max(0, maxW - font.getStringWidth(dots));
        return font.trimStringToWidth(text, limit) + dots;
    }
}
