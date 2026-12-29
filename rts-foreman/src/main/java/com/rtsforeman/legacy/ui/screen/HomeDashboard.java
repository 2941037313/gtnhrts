package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.api.ui.CraftingUiApi.StationSnapshot;
import com.rtsforeman.legacy.api.ui.RtsUiApi;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.nei.NeiFavoriteRecipes;
import com.rtsforeman.legacy.production.execution.ActiveMachineRun;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.actions.MachineProcessAction;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer;
import com.rtsforeman.legacy.ui.glass.RtsIcons;
import com.rtsforeman.legacy.ui.glass.RtsTrueTypeFont;
import com.rtsforeman.legacy.ui.theme.RtsTheme;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;
import static com.rtsforeman.legacy.ui.glass.LiquidGlassRenderer.drawRoundedRect;

/** Home side panels. Read world data on the station snapshot cadence, never from a draw loop. */
final class HomeDashboard {
    record Pattern(ItemKey key, ItemStack icon, String pin, int stock, boolean used) {}
    private record MachineRow(StationSnapshot station, HomeStatus.Machine state, String order) {}

    private final LiquidWidgets ui;
    private final LiquidCommanderScreen host;
    private final Consumer<String> toast;
    private final List<Pattern> patterns = new ArrayList<>();
    private final List<MachineRow> machines = new ArrayList<>();
    private int busy, idle;
    private long revision = -1;
    private Object world;

    HomeDashboard(LiquidWidgets ui, LiquidCommanderScreen host, Consumer<String> toast) {
        this.ui = ui;
        this.host = host;
        this.toast = toast;
    }

    int size() { return machines.size(); }

    boolean stale(Minecraft mc) {
        return world != mc.theWorld || revision != ProductionQueue.get().manualPinsRevision();
    }

    void refresh(Minecraft mc, List<StationSnapshot> stations, BlockPos3 feet) {
        world = mc.theWorld;
        var queue = ProductionQueue.get();
        revision = queue.manualPinsRevision();
        patterns.clear();
        machines.clear();
        busy = idle = 0;
        if (mc.theWorld == null || mc.thePlayer == null) return;
        if (!queue.patterns().isEmpty()) {
            var stock = StationRegistry.get().terminalStock();
            for (var saved : NeiFavoriteRecipes.savedRecipes()) {
                if (!saved.isPattern()) continue;
                var key = ItemKey.fromCanonicalKey(saved.key);
                if (key == null) continue;
                if (saved.icon != null) key = ItemKey.of(key.registryId, key.meta, saved.icon.getDisplayName());
                patterns.add(new Pattern(key, saved.icon, saved.recipePin(), stock.getOrDefault(key, 0),
                        !queue.getSuccessfulRoute(key).isEmpty()));
            }
            // Stable order within each group. Do not reorder shortcuts on each click.
            patterns.sort(Comparator.comparing(Pattern::used).reversed());
        }
        var job = TaskManager.get().getActiveJob();
        Map<BlockPos3, ActiveMachineRun> assigned = new HashMap<>();
        if (job != null) for (var run : job.getRunningRunsSnapshot()) {
            if (run.assignedStation != null) assigned.put(run.assignedStation.pos, run);
            if (run.parallel != null) for (var member : run.parallel.members) assigned.put(member.pos, run);
        }
        for (var station : stations) {
            if (station.type != StationType.GT_SINGLEBLOCK && station.type != StationType.GT_MULTIBLOCK
                    && station.type != StationType.VANILLA_FURNACE && station.type != StationType.RAILCRAFT_COKE_OVEN) continue;
            var run = assigned.get(station.pos);
            boolean allowed = StorageAccessConfig.get().stationAccess(station.station, feet) == StorageAccessConfig.Access.ALLOWED;
            var state = HomeStatus.machine(activity(mc, station), run != null,
                    run != null && run.hasRemainingInputsToLoad(),
                    run != null && (run.outputBlockedByInventory || run.waitingForCellsVisits > 0),
                    run != null && (run.sawActive || run.everSawActivity || run.collectedOutput > 0), allowed);
            String product = run == null ? "" : run.stage.recipe.primaryOutput.displayName
                    + "  " + run.collectedOutput + "/" + run.stage.expectedOutputCount;
            machines.add(new MachineRow(station, state, product));
            if (state.busy()) busy++;
            if (state == HomeStatus.Machine.IDLE) idle++;
        }
        machines.sort(Comparator.comparing(MachineRow::state).thenComparingDouble(row -> row.station.distanceBlocks));
    }

    /** null is a missing signal, distinct from a confirmed inactive machine. */
    private static Boolean activity(Minecraft mc, StationSnapshot station) {
        BlockPos3 p = station.station.getTelemetryPos();
        if (!mc.theWorld.blockExists(p.x, p.y, p.z)) return null;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        if (tile == null || tile.isInvalid()) return null;
        if (station.type == StationType.RAILCRAFT_COKE_OVEN) return MachineProcessAction.isRailcraftCokeOvenCooking(tile);
        if (station.type == StationType.VANILLA_FURNACE)
            return tile instanceof TileEntityFurnace oven ? oven.isBurning() : null;
        return GtMachineInspector.observedActivity(tile, station.station.metaTileId);
    }

    /** Walk, cleanup and deposit take over player control and call stopAll in TaskManager. */
    void runStandalone(int x, int y, String action, Runnable start) {
        if (!TaskManager.get().terminalBusy()) {
            start.run();
            return;
        }
        ui.openContextMenu("home_takeover", x, y, zhEn("将停止当前任务", "This will stop the current job"), List.of(
                LiquidWidgets.MenuOption.item(zhEn("取消", "Cancel"), false, ui::closePopup),
                new LiquidWidgets.MenuOption(zhEn("停止并", "Stop and ") + action, "", RtsIcons.Icon.STOP,
                        false, false, true, start)));
    }

    private static boolean over(int mx, int my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    static void panel(LiquidWidgets ui, int x, int y, int w, int h, boolean accent) {
        var pal = RtsTheme.resolvedPalette();
        ui.drawCard(x, y, w, h, false);
        if (accent) LiquidGlassRenderer.drawRoundedOutline(x, y, w, h, 10, 1.15f, RtsTheme.withAlpha(pal.accent, .65f));
    }

    static void tile(int x, int y, int w, int h, boolean hover, int edge) {
        var pal = RtsTheme.resolvedPalette();
        drawRoundedRect(x, y, w, h, 7, hover ? pal.trmInkHover() : pal.trmWorkspaceBg());
        LiquidGlassRenderer.drawRoundedOutline(x, y, w, h, 7, 1, hover ? pal.accent : edge);
    }

    void patterns(HomeLayout layout, int x, int y, int mx, int my, Consumer<Pattern> submit) {
        int w = layout.sideWidth(), h = layout.patternHeight();
        var pal = RtsTheme.resolvedPalette();
        var name = RtsTrueTypeFont.bold(11.5f);
        var sub = RtsTrueTypeFont.regular(10.5f);
        panel(ui, x, y, w, h, true);
        name.draw(name.trim(zhEn("常用样板 · 一键下单", "Patterns · Quick order"), w - 78), x + 12, y + 10, pal.trmAccentText());
        Runnable all = () -> host.openCraftingSubTab("pinned");
        ui.drawButton(null, x + w - 60, y + 4, 54, 24, zhEn("全部 ›", "All ›"), "text", mx, my, all, null);
        if (patterns.isEmpty()) {
            String text = zhEn("添加样板", "Add patterns");
            ui.drawIconTextButton(x + w / 2 - 72, y + 32 + (h - 65) / 2, 144, 28,
                    RtsIcons.Icon.PLUS, text, "ghost", mx, my, all, null);
            return;
        }
        int cols = layout.patternColumns(), rows = layout.patternRows();
        int total = (patterns.size() + cols - 1) / cols;
        int scroll = ui.registerScrollRegion("home_patterns", x, y + 32, w, h - 36, total, rows);
        int cellW = (w - 14 - (total > rows ? 6 : 0)) / cols, cellH = Math.min(60, (h - 36) / rows);
        for (int i = 0; i < rows * cols && i + scroll * cols < patterns.size(); i++) {
            Pattern item = patterns.get(i + scroll * cols);
            int sx = x + 10 + i % cols * cellW, sy = y + 32 + i / cols * cellH;
            int cw = cellW - 6, ch = cellH - 5;
            boolean hover = over(mx, my, sx, sy, cw, ch);
            tile(sx, sy, cw, ch, hover, pal.trmHairline());
            Minecraft mc = Minecraft.getMinecraft();
            if (item.icon != null) LiquidWidgets.drawItemStack(mc, mc.fontRenderer, item.icon, sx + 6, sy + (ch - 24) / 2);
            else RtsIcons.draw(RtsIcons.Icon.COPY, sx + 18, sy + ch / 2, 16, pal.muted);
            name.draw(name.trim(item.key.displayName, cw - 40), sx + 34, sy + ch / 2 - 14, pal.ink);
            String amount = zhEn("存 ", "Stock ") + HomeStatus.count(item.key, item.stock);
            sub.draw(sub.trim(amount, cw - 40), sx + 34, sy + ch / 2 + 1, item.stock == 0 ? pal.trmWarn() : pal.muted);
            if (hover) ui.deferTooltip(item.key.displayName + " · " + amount,
                    RtsI18n.pinSummary(item.pin) + "\n" + zhEn("左键入队 ", "Click to queue ")
                            + HomeStatus.count(item.key, HomeStatus.orderSize(item.key))
                            + zhEn(" · 右键选数量", " · Right-click for quantity"), mx, my);
            ui.addHit(sx, sy, cw, ch, () -> submit.accept(item),
                    () -> host.openQuantityPicker(item.key, item.icon, item.pin));
        }
        ui.drawThinScrollBar(x + w - 6, y + 32, h - 40, scroll, rows, total);
    }

    void machines(HomeLayout layout, int x, int y, int mx, int my, Runnable browse, Consumer<StationSnapshot> locate) {
        var pal = RtsTheme.resolvedPalette();
        var name = RtsTrueTypeFont.bold(11.5f);
        var sub = RtsTrueTypeFont.regular(10.5f);
        int w = layout.sideWidth(), h = layout.machineHeight();
        panel(ui, x, y, w, h, true);
        String counts = zhEn(busy + " 忙碌 · " + idle + " 空闲", busy + " busy · " + idle + " idle");
        int rest = machines.size() - busy - idle;
        if (rest > 0) counts += " · " + rest + " ?";
        name.draw(name.trim(zhEn("基地机器实况", "Machines"), w - sub.width(counts) - 32),
                x + 12, y + 10, pal.trmOk());
        sub.draw(counts, x + w - 12 - sub.width(counts), y + 11, pal.muted);
        if (over(mx, my, x, y, w, 30)) ui.deferTooltip(zhEn("查看工作区机器", "Manage machines"),
                zhEn("GT 机器、熔炉和焦炉 · 未同步或受限的机器不计入空闲",
                        "GT, furnaces and coke ovens · Unknown and excluded machines are not counted as idle"), mx, my);
        ui.addHit(x, y, w, 30, browse);
        if (machines.isEmpty()) {
            ui.drawIconTextButton(x + w / 2 - 86, y + 32 + (h - 65) / 2, 172, 28,
                    RtsIcons.Icon.SEARCH, zhEn("查看工作区机器", "Manage machines"), "ghost", mx, my, browse, null);
            return;
        }
        int rows = layout.machineRows(), total = machines.size();
        int scroll = ui.registerScrollRegion("home_machines", x, y + 32, w, h - 36, total, rows);
        int step = Math.min(55, (h - 36) / rows), rw = w - (total > rows ? 26 : 20);
        for (int i = 0; i < rows && i + scroll < total; i++) {
            var row = machines.get(i + scroll);
            var st = row.station;
            int sx = x + 10, sy = y + 32 + i * step, rh = step - 4;
            int color = switch (row.state) {
                case BLOCKED -> pal.trmDanger();
                case CHECK_OUTPUT, PROCESSING, RESERVED, LOADING -> pal.trmWarn();
                case IDLE -> pal.trmOk();
                default -> pal.muted;
            };
            String state = switch (row.state) {
                case BLOCKED -> zhEn("收料受阻", "Blocked");
                case LOADING -> zhEn("待补料", "Needs inputs");
                case CHECK_OUTPUT -> zhEn("待核对产物", "Check outputs");
                case PROCESSING -> zhEn("加工中", "Processing");
                case RESERVED -> zhEn("已占用", "Reserved");
                case IDLE -> zhEn("空闲", "Idle");
                case UNKNOWN -> zhEn("状态未知", "Unknown");
                case EXCLUDED -> zhEn("受限", "Excluded");
            };
            String distance = Math.round(st.distanceBlocks) + "m · " + state;
            boolean hover = over(mx, my, sx, sy, rw - 60, rh);
            tile(sx, sy, rw, rh, hover, pal.trmHairline());
            LiquidGlassRenderer.drawCircle(sx + 12, sy + rh / 2 - 6, 3.5, color);
            String label = st.displayName;
            if (st.tier > 0 && st.tier < RtsTheme.GT_TIER_NAMES.length
                    && !st.station.isBronzeSteam() && !st.station.isHighPressureSteam()
                    && !label.toUpperCase(java.util.Locale.ROOT).contains(RtsTheme.GT_TIER_NAMES[st.tier].toUpperCase(java.util.Locale.ROOT)))
                label += " (" + RtsTheme.GT_TIER_NAMES[st.tier] + ")";
            name.draw(name.trim(label, rw - 86), sx + 22, sy + rh / 2 - 14, pal.ink);
            sub.draw(sub.trim(distance, rw - 86), sx + 22, sy + rh / 2 + 1, pal.muted);
            if (hover) ui.deferTooltip(label + " · " + st.pos, distance
                    + (row.order.isEmpty() ? "" : "\n" + zhEn("本工序已收 ", "Stage collected ") + row.order), mx, my);
            ui.addHit(sx, sy, rw - 60, rh, () -> locate.accept(st));
            ui.icon(sx + rw - 58, sy + (rh - 26) / 2, 26, RtsIcons.Icon.TARGET, "text",
                    zhEn("前往机器 ", "Walk to ") + st.pos, mx, my, () -> runStandalone(mx, my, zhEn("前往机器", "walk to machine"),
                            () -> toast.accept(RtsUiApi.crafting().walkToStation(st.pos).message)));
            ui.icon(sx + rw - 30, sy + (rh - 26) / 2, 26, RtsIcons.Icon.SETTINGS, "text",
                    zhEn("管理机器", "Machine actions"), mx, my, () -> {
                        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
                        options.add(LiquidWidgets.MenuOption.item(zhEn("在工作区定位", "Locate in workspace"), false, () -> locate.accept(st)));
                        if (row.state == HomeStatus.Machine.IDLE)
                            options.add(LiquidWidgets.MenuOption.item(zhEn("清理机器", "Clean machine"), false,
                                    () -> runStandalone(mx, my, zhEn("清理机器", "clean machine"),
                                            () -> toast.accept(RtsUiApi.crafting().cleanupMachine(st.pos).message))));
                        ui.openContextMenu("home_station", mx, my, st.displayName, options);
                    });
        }
        ui.drawThinScrollBar(x + w - 6, y + 32, h - 40, scroll, rows, total);
    }
}
