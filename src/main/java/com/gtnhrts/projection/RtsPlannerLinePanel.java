package com.gtnhrts.projection;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.world.StationRegistry;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.platform.registry.RtsRegistries;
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

        // 面板外框底板
        g.fill(px, py, px + pw, py + ph, 0xE0141A24);
        drawBorder(g, px, py, pw, ph, 0xFF3A5270);

        // 顶部标题栏
        g.fill(px + 1, py + 1, px + pw - 1, py + HEADER_H, 0xFF1D2838);
        String title = RtsI18n.tr("gtnhrts.planner_dock.title", "GTNH Planner Line");
        g.drawString(font, title, px + 6, py + 6, 0xFF55E0FF, false);

        // 标题栏右侧的刷新与关闭按钮
        int closeX = px + pw - 16;
        int refreshX = closeX - 18;
        drawMiniBtn(g, font, refreshX, py + 3, 15, 14, "R",
                inRect(mouseX, mouseY, refreshX, py + 3, 15, 14), false, 0xFFD0E8FF);
        drawMiniBtn(g, font, closeX, py + 3, 14, 14, "x",
                inRect(mouseX, mouseY, closeX, py + 3, 14, 14), false, 0xFFFF9090);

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
        drawMiniBtn(g, font, prevX, ty, 14, 14, "<",
                inRect(mouseX, mouseY, prevX, ty, 14, 14), false, 0xFFCCCCCC);
        drawMiniBtn(g, font, nextX, ty, 14, 14, ">",
                inRect(mouseX, mouseY, nextX, ty, 14, 14), false, 0xFFCCCCCC);
        String trimmedPlan = trimText(font, planLabel, nextX - (prevX + 18));
        g.drawString(font, trimmedPlan, prevX + 18, ty + 3, 0xFFFFFFFF, false);

        // 第二操作行：[导入合成队列]（占满整行宽度；点击下方列表机器用于单机投影选择）
        int actY = ty + 18;
        int fullW = pw - 12;
        String queueText = RtsI18n.tr("gtnhrts.planner_dock.import_queue", "Import Outputs");
        drawMiniBtn(g, font, px + 6, actY, fullW, 15, queueText,
                inRect(mouseX, mouseY, px + 6, actY, fullW, 15),
                false, 0xFFFFD866);

        // 可滚动的机器列表区
        int listY = py + HEADER_H + TOOLBAR_H + 2;
        int listH = Math.max(24, ph - HEADER_H - TOOLBAR_H - FOOTER_H - 4);
        g.fill(px + 4, listY, px + pw - 4, listY + listH, 0xB00C1018);
        drawBorder(g, px + 4, listY, pw - 8, listH, 0xFF28374D);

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
            g.drawString(font, trimText(font, emptyMsg, pw - 18), px + 10, listY + 10, 0xFF99AABB, false);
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

                int bg = selected ? 0xCC204B66 : (hover ? 0xAA1F2D42 : 0x66121926);
                g.fill(px + 5, ry, px + pw - 5, ry + ROW_H - 1, bg);
                if (selected) {
                    drawBorder(g, px + 5, ry, pw - 10, ROW_H - 1, 0xFF55E0FF);
                }

                if (m.machineStack != null) {
                    g.renderItem(m.machineStack, px + 8, ry + 3);
                }

                int queued = i < rowQueued.length ? rowQueued[i] : 0;
                int stock = i < rowStock.length ? rowStock[i] : 0;

                String tierPrefix = (m.tier != null && !m.tier.isEmpty()) ? ("[" + m.tier + "] ") : "";
                String circuitSuffix = m.circuitNumber > 0 ? (" #" + m.circuitNumber) : "";
                String nameLine = trimText(font, tierPrefix + m.displayName + circuitSuffix, pw - 36);
                g.drawString(font, nameLine, px + 28, ry + 2, selected ? 0xFFFFFFFF : 0xFFE6EEF8, false);

                String subLine = RtsI18n.trf("gtnhrts.planner_dock.row_stats",
                        "Need:%d  Proj:%d  Stock:%d", m.requiredCount, queued, stock);
                int subColor = stock >= m.requiredCount ? 0xFF66EE99 : (queued > 0 ? 0xFF55D8FF : 0xFFFFCC66);
                g.drawString(font, trimText(font, subLine, pw - 36), px + 28, ry + 13, subColor, false);
            }
        }

        // 底部状态栏：投影队列统计摘要 + 自动建造开关 + 重试失败 + 清空虚影
        int fy = py + ph - FOOTER_H;
        g.fill(px + 1, fy, px + pw - 1, py + ph - 1, 0xFF17202E);
        int pending = cachedPending;
        int failed = cachedFailed;
        String summary = RtsI18n.trf("gtnhrts.planner_dock.proj_summary",
                "Projections: %d active, %d failed", pending, failed);
        g.drawString(font, trimText(font, summary, pw - 12), px + 6, fy + 4,
                failed > 0 ? 0xFFFF9966 : 0xFF99E6FF, false);

        int btnY = fy + 18;
        boolean autoOn = ProjectionManager.get().isAutoBuildEnabled();
        String autoTxt = autoOn
                ? RtsI18n.tr("gtnhrts.planner_dock.auto_on", "Auto:ON")
                : RtsI18n.tr("gtnhrts.planner_dock.auto_off", "Auto:OFF");
        int b1W = 68;
        int b2W = 64;
        int b3W = pw - 16 - b1W - b1W + 4;
        b3W = pw - 16 - b1W - b2W - 8;
        drawMiniBtn(g, font, px + 6, btnY, b1W, 18, autoTxt,
                inRect(mouseX, mouseY, px + 6, btnY, b1W, 18), autoOn,
                autoOn ? 0xFF55FF99 : 0xFFFFBB55);

        String retryTxt = RtsI18n.tr("gtnhrts.planner_dock.retry", "Retry");
        drawMiniBtn(g, font, px + 6 + b1W + 4, btnY, b2W, 18, retryTxt,
                inRect(mouseX, mouseY, px + 6 + b1W + 4, btnY, b2W, 18), false, 0xFFFFDD77);

        String clearTxt = RtsI18n.tr("gtnhrts.planner_dock.clear", "Clear");
        drawMiniBtn(g, font, px + 6 + b1W + 4 + b2W + 4, btnY, b3W, 18, clearTxt,
                inRect(mouseX, mouseY, px + 6 + b1W + 4 + b2W + 4, btnY, b3W, 18), false, 0xFFFF8888);
    }

    // =========================================================================
    //  内嵌式底坞渲染与输入处理（位于 UnifiedCommandDock 的 PLANNER 标签页内）
    // =========================================================================

    public void renderEmbedded(LegacyGuiGraphics g, FontRenderer font, ClientRtsController controller,
                               int px, int py, int pw, int ph, int mouseX, int mouseY) {
        refreshIfStale();
        if (pw < 120 || ph < 60) return;

        // 顶部工具栏行（高 20px，GTNH Planner 标题栏风格）：[<] 方案名称 (N) [>]  [刷新]  [导入产出]
        int barH = 20;
        g.fill(px, py, px + pw, py + barH, com.gtnhrts.ui.planner.PlannerTheme.NAMEBAR);
        g.fill(px, py + barH - 1, px + pw, py + barH, com.gtnhrts.ui.planner.PlannerTheme.SHADOW);

        int btnY = py + 3;
        int prevX = px + 4;
        drawMiniBtn(g, font, prevX, btnY, 14, 14, "<",
                inRect(mouseX, mouseY, prevX, btnY, 14, 14), false, com.gtnhrts.ui.planner.PlannerTheme.INK);

        String importLbl = RtsI18n.tr("gtnhrts.planner_dock.import_queue", "Import Outputs");
        int importW = Math.min(110, font.getStringWidth(importLbl) + 10);
        int importX = px + pw - importW - 4;
        drawMiniBtn(g, font, importX, btnY, importW, 14, importLbl,
                inRect(mouseX, mouseY, importX, btnY, importW, 14), false, com.gtnhrts.ui.planner.PlannerTheme.GOLD);

        int refreshX = importX - 18;
        drawMiniBtn(g, font, refreshX, btnY, 15, 14, "R",
                inRect(mouseX, mouseY, refreshX, btnY, 15, 14), false, com.gtnhrts.ui.planner.PlannerTheme.SELECTION);

        int nextX = refreshX - 18;
        drawMiniBtn(g, font, nextX, btnY, 14, 14, ">",
                inRect(mouseX, mouseY, nextX, btnY, 14, 14), false, com.gtnhrts.ui.planner.PlannerTheme.INK);

        String planLabel;
        if (!GtnhPlannerCompat.isLoaded()) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.not_loaded", "GTNH Planner not installed");
        } else if (snapshot == null) {
            planLabel = RtsI18n.tr("gtnhrts.planner_dock.no_plan", "No active plan");
        } else {
            planLabel = snapshot.planName + " (" + snapshot.totalMachineCount + ")";
        }
        g.drawString(font, trimText(font, planLabel, Math.max(30, nextX - (prevX + 18))),
                prevX + 18, py + 6, com.gtnhrts.ui.planner.PlannerTheme.INK, false);

        // 中部机器网格（GTNH Planner 凹槽背景 + 机器卡片 + 斜角物品槽 + 电压等级标签 + 5px 滚动条）
        int footH = 24;
        int listY = py + barH + 3;
        int listH = Math.max(24, ph - barH - footH - 6);
        int listX = px + 4;
        int listW = pw - 8;
        com.gtnhrts.ui.planner.PlannerTheme.drawWell(g, listX, listY, listW, listH);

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
            g.drawString(font, trimText(font, emptyMsg, listW - 12), listX + 8, listY + 10, com.gtnhrts.ui.planner.PlannerTheme.MUTED, false);
        } else {
            ItemStack selectedPreview = controller != null ? controller.getSelectedItemPreview() : null;
            int totalRows = ScrollMath.computeTotalVisualRows(machines.size(), cols);
            int maxRowScroll = ScrollMath.computeMaxScroll(machines.size(), cols, visibleRows);
            int colW = ScrollMath.computeEmbeddedColWidth(listW, cols, maxRowScroll, com.gtnhrts.ui.planner.PlannerTheme.SCROLLBAR_W);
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
                    com.gtnhrts.ui.planner.PlannerTheme.drawTile(cx, ry, colW, ROW_H - 2, selected, hover,
                            com.gtnhrts.ui.planner.PlannerTheme.GOLD);
                    com.gtnhrts.ui.planner.PlannerTheme.drawItemSlot(g, cx + 3, ry + 2);
                    if (m.machineStack != null) {
                        g.renderItem(m.machineStack, cx + 4, ry + 3);
                    }
                    int queued = idx < rowQueued.length ? rowQueued[idx] : 0;
                    int stock = idx < rowStock.length ? rowStock[idx] : 0;
                    int tx = cx + 23;
                    if (m.tier != null && !m.tier.isEmpty()) {
                        tx += com.gtnhrts.ui.planner.PlannerTheme.drawTierChipByName(font, m.tier, tx, ry + 2) + 3;
                    }
                    String circuitSuffix = m.circuitNumber > 0 ? (" #" + m.circuitNumber) : "";
                    String nameLine = trimText(font, m.displayName + circuitSuffix, Math.max(20, cx + colW - tx - 3));
                    g.drawString(font, nameLine, tx, ry + 3,
                            selected ? com.gtnhrts.ui.planner.PlannerTheme.GOLD : com.gtnhrts.ui.planner.PlannerTheme.INK, false);

                    String subLine = RtsI18n.trf("gtnhrts.planner_dock.row_stats",
                            "Need:%d  Proj:%d  Stock:%d", m.requiredCount, queued, stock);
                    int subColor = stock >= m.requiredCount
                            ? com.gtnhrts.ui.planner.PlannerTheme.OK_INK
                            : (queued > 0 ? com.gtnhrts.ui.planner.PlannerTheme.SELECTION : com.gtnhrts.ui.planner.PlannerTheme.GOLD);
                    g.drawString(font, trimText(font, subLine, colW - 26), cx + 23, ry + 13, subColor, false);
                }
            }
            com.gtnhrts.ui.planner.PlannerTheme.drawScrollBar(
                    listX + listW - com.gtnhrts.ui.planner.PlannerTheme.SCROLLBAR_W - 1,
                    listY + 2, listH - 4, startRow, maxRowScroll, visibleRows, totalRows);
        }

        // 底部控制栏行（高 24px，GTNH Planner 风格底栏）
        int fy = py + ph - footH;
        g.fill(px, fy, px + pw, py + ph, com.gtnhrts.ui.planner.PlannerTheme.NAMEBAR);
        g.fill(px, fy, px + pw, fy + 1, com.gtnhrts.ui.planner.PlannerTheme.SHADOW);
        g.fill(px, fy + 1, px + pw, fy + 2, com.gtnhrts.ui.planner.PlannerTheme.HIGHLIGHT);
        int pending = cachedPending;
        int failed = cachedFailed;
        boolean autoOn = ProjectionManager.get().isAutoBuildEnabled();

        int fBtnY = fy + 4;
        String clearTxt = RtsI18n.tr("gtnhrts.planner_dock.clear", "Clear");
        int b3W = Math.max(38, font.getStringWidth(clearTxt) + 10);
        int b3X = px + pw - b3W - 4;
        drawMiniBtn(g, font, b3X, fBtnY, b3W, 16, clearTxt,
                inRect(mouseX, mouseY, b3X, fBtnY, b3W, 16), false, com.gtnhrts.ui.planner.PlannerTheme.RED_INK);

        String retryTxt = RtsI18n.tr("gtnhrts.planner_dock.retry", "Retry");
        int b2W = Math.max(38, font.getStringWidth(retryTxt) + 10);
        int b2X = b3X - b2W - 4;
        drawMiniBtn(g, font, b2X, fBtnY, b2W, 16, retryTxt,
                inRect(mouseX, mouseY, b2X, fBtnY, b2W, 16), false, com.gtnhrts.ui.planner.PlannerTheme.GOLD);

        String autoTxt = autoOn
                ? RtsI18n.tr("gtnhrts.planner_dock.auto_on", "Auto:ON")
                : RtsI18n.tr("gtnhrts.planner_dock.auto_off", "Auto:OFF");
        int b1W = Math.max(54, font.getStringWidth(autoTxt) + 10);
        int b1X = b2X - b1W - 4;
        drawMiniBtn(g, font, b1X, fBtnY, b1W, 16, autoTxt,
                inRect(mouseX, mouseY, b1X, fBtnY, b1W, 16), autoOn,
                autoOn ? com.gtnhrts.ui.planner.PlannerTheme.OK_INK : com.gtnhrts.ui.planner.PlannerTheme.AMBER_INK);

        String summary = RtsI18n.trf("gtnhrts.planner_dock.proj_summary",
                "Projections: %d active, %d failed", pending, failed);
        g.drawString(font, trimText(font, summary, Math.max(40, b1X - px - 10)),
                px + 6, fy + 8,
                failed > 0 ? com.gtnhrts.ui.planner.PlannerTheme.RED_INK : com.gtnhrts.ui.planner.PlannerTheme.SELECTION, false);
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
                    ? (listX + listW - (com.gtnhrts.ui.planner.PlannerTheme.SCROLLBAR_W + 4))
                    : (listX + listW - 2);
            if (maxRowScroll > 0 && mouseX >= usableRight) {
                double frac = Math.max(0.0, Math.min(1.0, (mouseY - (listY + 2)) / Math.max(1.0, listH - 4)));
                scrollOffset = ScrollMath.clampScrollOffset((int) Math.round(frac * maxRowScroll), count, cols, visibleRows);
                return true;
            }
            int colW = ScrollMath.computeEmbeddedColWidth(listW, cols, maxRowScroll, com.gtnhrts.ui.planner.PlannerTheme.SCROLLBAR_W);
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

    private static void drawMiniBtn(LegacyGuiGraphics g, FontRenderer font, int x, int y, int w, int h,
                                    String label, boolean hovered, boolean active, int textColor) {
        int fill = active ? com.gtnhrts.ui.planner.PlannerTheme.KEY_GREEN
                : (hovered ? com.gtnhrts.ui.planner.PlannerTheme.KEY_HOVER : com.gtnhrts.ui.planner.PlannerTheme.KEY);
        int edge = active ? com.gtnhrts.ui.planner.PlannerTheme.OK_INK
                : (hovered ? com.gtnhrts.ui.planner.PlannerTheme.GOLD : com.gtnhrts.ui.planner.PlannerTheme.KEY_EDGE);
        com.gtnhrts.ui.planner.PlannerTheme.drawKey(g, x, y, w, h, fill,
                hovered ? com.gtnhrts.ui.planner.PlannerTheme.HIGHLIGHT : com.gtnhrts.ui.planner.PlannerTheme.KEY_HI,
                com.gtnhrts.ui.planner.PlannerTheme.KEY_LO, edge, active ? com.gtnhrts.ui.planner.PlannerTheme.OK_INK : 0);
        String t = trimText(font, label, w - 4);
        int tx = x + Math.max(2, (w - font.getStringWidth(t)) / 2);
        int ty = y + Math.max(1, (h - font.FONT_HEIGHT) / 2);
        g.drawString(font, t, tx, ty, textColor, false);
    }

    private static void drawBorder(LegacyGuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x, y, x + w, y + 1, color);
        g.fill(x, y + h - 1, x + w, y + h, color);
        g.fill(x, y, x + 1, y + h, color);
        g.fill(x + w - 1, y, x + w, y + h, color);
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
