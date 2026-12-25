package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.ProductionLineUiApi;
import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.UiActionResult;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.screen.StorageListRow.Kind;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.TransferMode;
import com.gtnhrts.world.StorageAccessConfig.WorkArea;
import com.gtnhrts.world.WorldStation;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 日常使用只需选择设备、移除或恢复。旧授权在范围详情中单独管理。 */
final class WorkAreaPage {
    enum Tab { MACHINES, STORAGE, AREAS }
    private enum View { DEVICES, REMOVED, RANGE, LEGACY }
    private View view = View.DEVICES;
    private final FacilityEditor editor;
    private final java.util.Set<String> expanded = new java.util.HashSet<>();

    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Runnable enterBuilder;
    private final Consumer<UnifiedBindDraft> startUnifiedBinding;
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private final StorageUiApi storage = StorageUiApi.get();
    private final ProductionLineUiApi lineApi = RtsUiApi.lines();

    private Tab tab = Tab.MACHINES;
    private StorageListRow renaming;
    private LiquidWidgets.TextInput rename;
    private final Map<BlockPos3, String> stationNames = new HashMap<>();
    private final Map<BlockPos3, ProductionLine> proxyByMachine = new HashMap<>();
    private final Map<BlockPos3, String> ioPortOwner = new HashMap<>();
    private LiquidWidgets.TextInput search;
    private List<WorkArea> areas = List.of();
    private List<ProductionLine> allLines = List.of();
    private List<StorageListRow> marks = List.of();
    private List<String> areaCounts = List.of();
    private List<StationRow> stations = List.of();
    private int machines, usable, containers, readable;
    private String worldId, lastFilter;
    private int revision;
    private long refreshAt, scanAfter;
    private boolean scanning;
    private RtsTheme.Palette palette;
    private RtsTrueTypeFont bold, sub;
    private int x, y, w, bottom, mx, my;

    WorkAreaPage(LiquidWidgets ui, Consumer<String> toast, Runnable enterBuilder,
                 Consumer<UnifiedBindDraft> startUnifiedBinding) {
        this.ui = ui;
        this.toast = toast;
        this.enterBuilder = enterBuilder;
        this.startUnifiedBinding = startUnifiedBinding;
        editor = new FacilityEditor(ui, toast, this::beginPick, this::openPorts, this::areaSaved);
    }

    boolean drop(com.gtnhrts.production.recipe.ItemKey key) { return editor.drop(key); }
    boolean back() {
        if (!portEditor) return editor.back();
        leavePorts();
        return true;
    }

    void registerInputs() {
        editor.registerInputs();
        rename = ui.registerInput("wa_rename", "", zhEn("规则名称", "Rule name"), 36);
        rename.onEnter = this::saveRename;
        search = ui.registerInput("wa_search", "", zhEn("名称、类型或坐标", "Name, type or position"), 60);
    }

    void open(String target) {
        switchTo(switch (target) {
            case "storage", "filter" -> Tab.STORAGE;
            case "areas", "lists", "diag", "lines", "passive" -> Tab.AREAS;
            default -> Tab.MACHINES;
        });
        if ("lists".equals(target) || "diag".equals(target)) show(View.RANGE);
    }

    void locate(WorldStation station) {
        switchTo(station.type == StationType.STORAGE ? Tab.STORAGE : Tab.MACHINES);
        if (rules.isRemovedHere(station.pos, tab == Tab.STORAGE)) view = View.REMOVED;
        search.value = station.pos.toString();
    }

    Tab selectedTab() { return tab; }

    void switchTo(Tab target) {
        if (target == null) target = Tab.MACHINES;
        view = View.DEVICES;
        editor.close();
        expanded.clear();
        tab = target;
        portEditor = false;
        controller = null;
        renaming = null;
        if (search != null) search.value = "";
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
    }

    private record StationRow(WorldStation station, Access reason, boolean fetch, boolean deposit, String text) {
        boolean available() {
            return station.type == StationType.STORAGE ? fetch || deposit : reason == Access.ALLOWED;
        }
    }

    private void refresh() {
        boolean busy = ClientWarmupManager.get().isStationScanPending();
        long now = System.currentTimeMillis();
        if (now < refreshAt && scanning == busy && revision == rules.getRevision()) return;
        rules.ensureLoadedCurrent();
        ProductionLineStore.get().ensureLoadedCurrent();
        if (worldId != null && !worldId.equals(rules.worldId())) {
            ui.closePopup();
            search.value = "";
            switchTo(Tab.MACHINES);
        }
        worldId = rules.worldId();
        scanning = busy;
        refreshAt = now + 850;
        areas = rules.getWorkAreas();
        allLines = ProductionLineStore.get().forEditing();
        marks = StorageListRow.all(storage, rules);
        marks.sort(java.util.Comparator.comparing(row -> row.region() == null));
        revision = rules.getRevision();

        BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
        if (!busy && !editor.active() && feet != null && now >= scanAfter
                && !com.gtnhrts.production.execution.TaskManager.get().terminalBusy()) {
            scanAfter = now + 10_000L;
            if (!StationRegistry.get().hasRecentStationScan(feet)) rescan();
        }
        if (!busy && tab == Tab.MACHINES) {
            StationRegistry.get().refreshSyncedMachines(Minecraft.getMinecraft().theWorld, feet);
        }
        List<StationRow> rows = new ArrayList<>();
        stationNames.clear();
        machines = usable = containers = readable = 0;
        var registry = StationRegistry.get();
        var discovered = new ArrayList<>(registry.getDiscoveredStationsForManagement(feet));
        WorldStation wireless = registry.discoveredAt(WorldStation.AE2_WIRELESS_POS);
        if (wireless != null) discovered.add(wireless);
        var seen = new java.util.HashSet<BlockPos3>();
        for (WorldStation station : discovered) {
            if (!seen.add(station.pos)) continue;
            BlockPos3 partner = rules.chestPartner(station.pos);
            if (partner != null && seen.contains(partner)) continue;
            if (station.displayName != null) stationNames.put(station.pos, station.displayName);
            boolean box = station.type == StationType.STORAGE;
            Access access = rules.stationAccess(station, feet);
            if (access == Access.ALLOWED && station.type == StationType.GT_MULTIBLOCK
                    && !GtMachineInspector.bindingLive(Minecraft.getMinecraft().theWorld, station.pos))
                access = Access.ATTACHMENT;
            boolean fetch = box && rules.isStorageReadable(station.pos, feet);
            boolean deposit = box && rules.isStorageWritable(station.pos, feet);
            if (box) {
                containers++;
                if (fetch) readable++;
                if (access == Access.ALLOWED && !fetch && !deposit) access = Access.TRANSFER_DISABLED;
            } else {
                machines++;
                if (access == Access.ALLOWED) usable++;
            }
            String text = station.displayName + " " + station.pos + " "
                    + LiquidCommanderScreen.formatStationType(station.type) + " " + station.machineId;
            rows.add(new StationRow(station, access, fetch, deposit, text.toLowerCase(Locale.ROOT)));
        }
        stations = rows;

        proxyByMachine.clear();
        ioPortOwner.clear();
        for (ProductionLine line : allLines) {
            if (line.machinePos != null) proxyByMachine.put(line.machinePos, line);
            for (var peer : line.setup.peers()) proxyByMachine.put(peer, line);
            for (var port : line.inputPorts) if (!port.isAe2()) ioPortOwner.put(port.pos, zhEn("进料 · ", "Input · ") + line.name);
            for (var port : line.outputPorts) if (!port.isAe2()) ioPortOwner.put(port.pos, zhEn("出料 · ", "Output · ") + line.name);
        }

        areaCounts = areas.stream().map(area -> {
            int devices = 0, boxes = 0;
            for (StationRow row : rows) {
                if (!area.region().contains(row.station.pos)) continue;
                if (row.station.type == StationType.STORAGE) boxes++;
                else devices++;
            }
            return switch (area.scope()) {
                case MACHINES -> devices + zhEn(" 台机器", " stations");
                case STORAGE -> boxes + zhEn(" 个容器", " containers");
                case BOTH -> devices + zhEn(" 台机器  ·  ", " stations  ·  ") + boxes + zhEn(" 个容器", " containers");
            };
        }).toList();

        lastFilter = null;
    }

    void render(int left, int top, int width, int height, int mouseX, int mouseY) {
        refresh();
        x = left;
        y = top + 78;
        w = width;
        bottom = top + height;
        mx = mouseX;
        my = mouseY;
        palette = RtsTheme.resolvedPalette();
        bold = RtsTrueTypeFont.bold(12.5f);
        sub = RtsTrueTypeFont.regular(11.5f);
        RtsTrueTypeFont heading = RtsTrueTypeFont.bold(18);
        String title = zhEn("工作区", "Work areas");
        if (editor.active()) {
            if (portEditor) {
                y = top;
                drawPorts();
            } else editor.render(x, top, w, height, mx, my);
            return;
        }
        heading.draw(title, x, top + 3, palette.ink);
        int right = x + w;
        boolean lines = tab == Tab.AREAS;
        int btn = w < 332 ? 32 : 104;
        String action = lines ? zhEn("新建产线", "New line") : zhEn("批量操作", "Batch");
        if (ui.drawIconTextButton(right - btn, top, btn, 32, lines ? Icon.PLUS : Icon.LIST,
                btn == 32 ? "" : action, lines ? "primary" : "ghost", mx, my,
                inThisWorld(lines ? this::newLineMenu : this::batchMenu), null)) ui.deferTooltip(action, mx, my);
        ui.icon(right - btn - 38, top, 32, Icon.SETTINGS, view == View.RANGE ? "on" : "text",
                zhEn("工作范围", "Work range"), mx, my, () -> show(View.RANGE));
        ui.icon(right - btn - 76, top, 32, Icon.REFRESH, scanning ? "on" : "text",
                scanning ? zhEn("正在扫描", "Scanning") : zhEn("刷新附近设备", "Refresh devices"), mx, my, this::rescan);
        String[] tabs = {zhEn("机器", "Machines"), zhEn("仓储", "Storage"), zhEn("产线", "Lines")};
        ui.drawTabs("work_tabs", x, top + 36, w, 32, tabs, tab.ordinal(), mx, my, i -> switchTo(Tab.values()[i]));
        if (portEditor) drawPorts();
        else if (view == View.RANGE || view == View.LEGACY) drawRange();
        else if (lines) drawLines();
        else drawStations(tab == Tab.STORAGE);
    }

    private void rescan() {
        if (!scanning) ClientWarmupManager.get().requestStationScan(Minecraft.getMinecraft());
        refreshAt = 0;
    }

    private void show(View next) {
        view = next;
        portEditor = false;
        if (search != null) search.value = "";
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
    }

    private void beginPick(UnifiedBindDraft draft) { startUnifiedBinding.accept(draft); }

    private void newLineMenu() {
        popup(zhEn("选择生产设备或区域", "Choose a device or area"), List.of(
                action(zhEn("选择机器", "Pick a machine"), () -> beginPick(UnifiedBindDraft.select(
                        UnifiedBindDraft.Context.MACHINES, UnifiedBindDraft.Mode.SELECT, zhEn("选择一台机器", "Pick one machine"), points -> {
                    var st = points.size() == 1 ? StationRegistry.get().discoveredAt(points.get(0)) : null;
                    if (!canConfigure(st)) return UiActionResult.fail(zhEn("选择已识别的 GT 机器或熔炉", "Pick a GT machine or furnace"));
                    editor.openMachine(st, proxyByMachine.get(st.pos));
                    return UiActionResult.ok("");
                }))),
                action(zhEn("选择输出箱或储罐", "Pick an output or tank"), () -> editor.startAtOutput(null)),
                action(zhEn("框选生产区域", "Select production area"), editor::startArea),
                action(zhEn("修正多台控制器的仓室", "Adjust linked controllers"), () -> beginPick(UnifiedBindDraft.multiblock())),
                action(zhEn("查看多方块控制器", "Review controllers"), () -> openPorts(null))));
    }

    private void batchMenu() {
        boolean boxes = tab == Tab.STORAGE;
        boolean remove = view != View.REMOVED;
        String verb = remove ? zhEn("移除", "Remove") : zhEn("恢复", "Restore");
        popup(verb, List.of(
                action(zhEn("逐个点选", "Select devices"), () -> beginPick(UnifiedBindDraft.select(
                        boxes ? UnifiedBindDraft.Context.STORAGE : UnifiedBindDraft.Context.MACHINES,
                        remove ? UnifiedBindDraft.Mode.REMOVE : UnifiedBindDraft.Mode.RESTORE, verb, positions -> {
                    for (var pos : positions) {
                        var device = StationRegistry.get().discoveredAt(pos);
                        if ((device == null || (device.type == StationType.STORAGE) != boxes)
                                && (remove || !rules.isRemovedHere(pos, boxes)))
                            return UiActionResult.fail(zhEn("设备类型不符，请撤回 ", "Wrong device type · ") + pos);
                    }
                    rules.setRemoved(positions, boxes, remove);
                    return UiActionResult.ok(verb + " × " + positions.size());
                }))),
                action(zhEn("框选区域（含以后放置的设备）", "Select area including future devices"), () ->
                        beginPick(UnifiedBindDraft.select(UnifiedBindDraft.Context.AREAS,
                                remove ? UnifiedBindDraft.Mode.REMOVE : UnifiedBindDraft.Mode.RESTORE, verb, points -> {
                    var a = points.get(0);
                    var b = points.get(1);
                    rules.setRemovedArea(new com.gtnhrts.world.PassiveBlacklistStore.Region(verb,
                            a.x,a.y,a.z,b.x,b.y,b.z), boxes, remove);
                    return UiActionResult.ok(zhEn("范围已更新", "Area updated"));
                })))));
    }

    private boolean hover(int left, int top, int width, int height) {
        return mx >= left && mx < left + width && my >= top && my < top + height;
    }

    private void hint(String text, int top, boolean warning) {
        String line = sub.trim(text, w - 20);
        sub.draw(line, x + 10, top, warning ? palette.trmWarn() : palette.muted);
        if (!text.equals(line) && hover(x, top, w, 16)) ui.deferTooltip(text, mx, my);
    }

    private void changed(String message) {
        refreshAt = 0;
        if (!message.isEmpty()) toast.accept(message);
    }

    private void popup(String title, List<LiquidWidgets.MenuOption> options) {
        ui.openContextMenu("work_actions", mx, my, title, options);
    }

    private Runnable inThisWorld(Runnable task) {
        String openedIn = worldId;
        return () -> {
            ui.closePopup();
            rules.ensureLoadedCurrent();
            if (openedIn != null && openedIn.equals(rules.worldId())) task.run();
        };
    }

    private LiquidWidgets.MenuOption action(String label, Runnable task) {
        return LiquidWidgets.MenuOption.item(label, false, inThisWorld(task));
    }

    private void confirm(String title, Runnable task) {
        popup(title, List.of(action(zhEn("取消", "Cancel"), () -> {}),
                new LiquidWidgets.MenuOption(zhEn("确认删除", "Confirm removal"), "", Icon.TRASH,
                        false, true, true, inThisWorld(task))));
    }

    private void list(int top, int total, String empty, java.util.function.BiConsumer<Integer, Integer> draw) {
        int height = bottom - top;
        if (height < 44) return;
        if (total == 0) {
            ui.drawCard(x, top, w, Math.min(60, height), false);
            hint(empty, top + (Math.min(60, height) - 16) / 2, false);
            return;
        }
        int count = Math.min(total, height / 44);
        int rowsHeight = count * 44;
        int offset = ui.registerScrollRegion("wa_rows", x, top, w, rowsHeight, total, count);
        ui.drawCard(x, top, w, rowsHeight, false);
        for (int i = offset; i < total && i < offset + count; i++) {
            int rowY = top + (i - offset) * 44;
            if (i > offset) LiquidGlassRenderer.drawRoundedRect(x + 12, rowY, w - 24, 1, 0.5, palette.trmHairline());
            if (hover(x, rowY, w - 10, 44)) ui.drawRow(x + 3, rowY + 2, w - 12, 40, false, true);
            draw.accept(i, rowY);
        }
        ui.drawThinScrollBar(x + w - 5, top, rowsHeight, offset, count, total);
    }

    private static String[] scopes() {
        return new String[]{zhEn("仅机器", "Machines"), zhEn("仅仓储", "Storage"), zhEn("两者", "Both")};
    }

    private void drawRange() {
        boolean legacy = view == View.LEGACY;
        ui.icon(x, y, 32, Icon.CHEVRON_LEFT, "text", zhEn("返回", "Back"), mx, my,
                () -> show(legacy ? View.RANGE : View.DEVICES));
        if (legacy) {
            bold.draw(zhEn("原有权限与保护", "Saved restrictions"), x + 40, y + 7, palette.ink);
            list(y + 42, marks.size(), zhEn("没有旧记录", "No previous rules"),
                    (i, ry) -> drawMarkRow(marks.get(i), ry));
            return;
        }
        String range = rules.stationRadius() == rules.getStorageScanRadius()
                ? rules.stationRadius() + zhEn(" 格", " blocks") : zhEn("沿用原设置", "Previous range");
        ui.drawIconTextButton(x + 38, y, w - 120, 32, Icon.TARGET, zhEn("扫描范围 · ", "Range · ") + range,
                "ghost", mx, my, () -> {
                    var options = new ArrayList<LiquidWidgets.MenuOption>();
                    for (int r : new int[]{8,16,32,48,64,96,128,192,256})
                        options.add(action(r + zhEn(" 格", " blocks"), () -> { rules.setWorkRadius(r); rescan(); }));
                    popup(zhEn("机器和仓储的扫描半径", "Device radius"), options);
                }, null);
        ui.icon(x + w - 76, y, 32, Icon.PLUS, "primary", zhEn("限定基地范围", "Limit to an area"), mx, my,
                () -> popup(zhEn("限定基地范围", "Base boundary"), List.of(
                        action(zhEn("选择两个对角", "Pick corners"), () -> beginPick(UnifiedBindDraft.select(
                                UnifiedBindDraft.Context.AREAS, UnifiedBindDraft.Mode.AREA_BOTH,
                                zhEn("限定基地范围", "Base boundary"), points -> rules.addWorkArea(
                                        zhEn("基地 ", "Base ") + (areas.size() + 1), AreaScope.BOTH, points.get(0), points.get(1))
                                ? UiActionResult.ok(zhEn("工作范围已更新", "Area saved"))
                                : UiActionResult.fail(zhEn("范围重复或无效", "Duplicate or invalid area"))))),
                        action(zhEn("俯视框选", "Select in 3D"), () -> {
                            RegionDrawDraft.beginWorkArea(zhEn("基地 ", "Base ") + (areas.size() + 1), AreaScope.BOTH);
                            enterBuilder.run();
                        }))));
        if (!marks.isEmpty()) ui.icon(x + w - 36, y, 32, Icon.LOCK, "text",
                zhEn("原有权限与保护", "Saved restrictions"), mx, my, () -> show(View.LEGACY));
        list(y + 42, areas.size(), zhEn("默认使用附近设备。点 + 可限制在自己的基地内。", "Use nearby devices. Add a boundary with +."),
                (i, ry) -> drawWorkAreaRow(areas.get(i), i, ry));
    }

    private void drawLines() {
        ui.drawTextInputWithIcon(search, x, y, w, 32, Icon.SEARCH);
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        var found = allLines.stream().filter(l -> (l.name + " " + l.getAnchorPos()).toLowerCase(Locale.ROOT).contains(q)).toList();
        list(y + 42, found.size(), zhEn("普通机器已自动识别。有专用进出料或持续产物时再新建产线。", "Add a line for dedicated ports or continuous output."), (i, ry) -> {
            ProductionLine pl = found.get(i);
            String detail = pl.machinePos != null ? formatExternalIoBrief(pl)
                    : pl.outputPorts.isEmpty() ? zhEn("仅保护区域", "Protected area")
                    : !pl.blackBoxRecipes.isEmpty() ? pl.blackBoxRecipes.size() + zhEn(" 张配方", " recipes")
                    : pl.passiveOutputs.size() + zhEn(" 种持续产物", " continuous outputs");
            if (ProductionLineStore.get().pending(pl.id)) {
                textRow(pl.name + zhEn(" · 待生效", " · Pending"), zhEn("本单完成后更新，离开世界前请确认已生效", "Applies after this order in this session"), ry, w - 24, palette.muted);
                return;
            }
            textRow(pl.name + (pl.enabled ? "" : zhEn(" · 已暂停", " · Paused")), detail + " · " + pl.getAnchorPos(),
                    ry, w - 132, pl.enabled ? palette.ink : palette.muted);
            Runnable edit = inThisWorld(() -> editor.open(pl));
            ui.addHit(x, ry, w - 120, 44, edit, edit);
            ui.icon(x + w - 114, ry + 7, 30, Icon.EDIT, "text", zhEn("编辑产线", "Edit line"), mx, my, edit);
            ui.icon(x + w - 78, ry + 7, 30, pl.enabled ? Icon.PAUSE : Icon.PLAY, "text",
                    pl.enabled ? zhEn("暂停并保留保护", "Pause and protect") : zhEn("恢复生产", "Resume"), mx, my,
                    inThisWorld(() -> changed(lineApi.setLineEnabled(pl.id, !pl.enabled).message)));
            ui.icon(x + w - 42, ry + 7, 30, Icon.TRASH, "text", zhEn("删除并解除产线保护", "Delete and release ports"), mx, my,
                    () -> confirm(zhEn("删除并解除保护 · ", "Delete and release · ") + pl.name, () -> {
                        if (lineApi.getLine(pl.id) == pl && lineApi.removeLine(pl.id)) changed(zhEn("已删除产线", "Line deleted"));
                        else changed(zhEn("产线已变化或仍在生产", "Line changed or in use"));
                    }));
        });
    }

    private void drawWorkAreaRow(WorkArea area, int idx, int ry) {
        int end = x + w - 14;
        int scopeWidth = w < 330 ? 86 : 104;
        int scopeX = end - 120 - scopeWidth;
        String title = area.region().label + zhEn("  ·  工作区", "  ·  Work area");
        String detail = idx >= 0 && idx < areaCounts.size() ? areaCounts.get(idx) : "";
        String bounds = StorageListRow.bounds(area.region());
        int width = scopeX - x - 18;
        if (sub.width(detail + "    " + bounds) <= width) detail += "    " + bounds;
        textRow(title, detail, ry, width, area.enabled() ? palette.ink : palette.muted);
        if (hover(x, ry, scopeX - x, 44)) ui.deferTooltip(area.region().label, bounds, mx, my);

        String[] labels = scopes();
        ui.drawDropdown("wa_scope_" + idx, scopeX, ry + 7, scopeWidth, 30,
                labels[area.scope().ordinal()], labels, area.scope().ordinal(), mx, my,
                index -> editArea(area, AreaScope.values()[index], area.enabled()));
        if (hover(scopeX, ry + 7, scopeWidth, 30)) scopeHelp();
        ui.drawSwitch("wa_enabled_" + idx, end - 76, ry + 12, area.enabled(),
                () -> editArea(area, area.scope(), !area.enabled()));
        if (hover(end - 80, ry + 8, 44, 28)) ui.deferTooltip(area.enabled()
                ? zhEn("停用工作区", "Disable area") : zhEn("启用工作区", "Enable area"), mx, my);
        ui.icon(end - 30, ry + 7, 30, Icon.TRASH, "text", zhEn("删除工作区", "Delete area"), mx, my,
                () -> confirm(zhEn("删除工作区 · ", "Delete area · ") + area.region().label, () -> {
                    if (rules.removeWorkArea(area)) changed(zhEn("工作区已删除", "Area removed"));
                    else changed(zhEn("工作区已变化，请重新选择", "Area changed. Select it again."));
                }));
    }

    private void drawMarkRow(StorageListRow row, int ry) {
        if (row.equals(renaming)) {
            ui.drawTextInputWithIcon(rename, x + 10, ry + 6, w - 94, 32, Icon.EDIT);
            ui.icon(x + w - 78, ry + 7, 30, Icon.CHECK, "primary", zhEn("保存名称", "Save name"),
                    mx, my, this::saveRename);
            ui.icon(x + w - 44, ry + 7, 30, Icon.CLOSE, "ghost", zhEn("取消", "Cancel"),
                    mx, my, () -> renaming = null);
            return;
        }
        String label = markLabel(row);
        String key = row.kind().name() + row.coordinates();
        boolean located = ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key);
        textRow(label, row.coordinates(), ry, w - 130, located ? palette.accent : palette.ink);
        if (hover(x, ry, w - 116, 44)) ui.deferTooltip(label, row.coordinates(), mx, my);
        ui.icon(x + w - 112, ry + 7, 30, Icon.TARGET, located ? "primary" : "text",
                located ? zhEn("取消高亮", "Stop highlighting") : zhEn("转向并高亮此处 20 秒", "Face and highlight for 20 seconds"),
                mx, my, inThisWorld(() -> {
                    Minecraft mc = Minecraft.getMinecraft();
                    if (ProjectionRenderer.isLocated(mc, key)) {
                        ProjectionRenderer.clearLocatedMark();
                        return;
                    }
                    ProjectionRenderer.locate(mc, key, row.highlightBounds(),
                            row.kind() == Kind.WHITELIST || row.kind() == Kind.MACHINE_ALLOW);
                    Builder3DHud.GlobalToastBus.post(label + "  " + row.coordinates());
                    if (mc.currentScreen instanceof LiquidCommanderScreen screen) screen.requestAnimatedClose();
                }));
        if (row.kind() != Kind.PASSIVE) {
            ui.icon(x + w - 78, ry + 7, 30, Icon.EDIT, "text", zhEn("重命名", "Rename"), mx, my,
                    inThisWorld(() -> {
                        renaming = row;
                        rename.value = row.customName(rules);
                        ui.setFocusedInputId(rename.id);
                        rename.caretPos = rename.value.length();
                        rename.allSelected = true;
                    }));
        }
        ui.icon(x + w - 44, ry + 7, 30, Icon.TRASH, "text", zhEn("移除规则", "Remove rule"), mx, my,
                () -> confirm(label + " " + row.coordinates(), () -> {
                    if (ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key)) ProjectionRenderer.clearLocatedMark();
                    changed(row.remove(storage).message);
                }));
    }

    private void scopeHelp() {
        ui.deferTooltip(zhEn("多个启用区域合并生效，移除和产线保护仍有效。", "Active areas combine. Exclusions still apply."), mx, my);
    }

    private void editArea(WorkArea area, AreaScope next, boolean enabled) {
        boolean updated = rules.updateWorkArea(area, next, enabled);
        changed(updated ? zhEn("工作区已更新", "Area updated")
                : zhEn("区域重复或已变化，请重新选择", "Area already exists or has changed"));
    }

    void areaSaved() {
        if (search != null) search.value = "";
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
    }

    private void textRow(String title, String detail, int ry, int width, int color) {
        bold.draw(bold.trim(title, width), x + 11, ry + 5, color);
        sub.draw(sub.trim(detail, width), x + 11, ry + 23, palette.muted);
    }

    private String markLabel(StorageListRow row) {
        String label = row.customName(rules);
        if (label.isEmpty() && row.block() != null) label = stationNames.getOrDefault(row.block(), "");
        String type = row.kind().title();
        return label.isBlank() || label.equals(type) ? type : label + "  ·  " + type;
    }

    private void saveRename() {
        if (renaming == null) return;
        if (rename.value.isBlank()) {
            toast.accept(zhEn("请输入名称", "Enter a name"));
            return;
        }
        rules.ensureLoadedCurrent();
        boolean ok = worldId != null && worldId.equals(rules.worldId()) && renaming.rename(rules, rename.value);
        renaming = null;
        ui.setFocusedInputId(null);
        changed(ok ? zhEn("名称已保存", "Name saved") : zhEn("名单已变化，请重新选择", "List changed. Select the entry again."));
    }

    private boolean portEditor;
    private BlockPos3 controller;
    private GtMachineInspector.Controller choices;
    private final Map<BlockPos3, MultiblockBinding.Port> selectedPorts = new java.util.LinkedHashMap<>();
    private final java.util.EnumSet<MultiblockBinding.Kind> overrides = java.util.EnumSet.noneOf(MultiblockBinding.Kind.class);
    private final List<BlockPos3> portRows = new ArrayList<>();
    private Map<BlockPos3, String> controllers;

    private MultiblockBinding openedBinding;

    private void leavePorts() {
        if (editor.active()) {
            portEditor = false;
            controller = null;
        } else if (controller == null) switchTo(Tab.MACHINES);
        else openPorts(null);
    }

    private void openPorts(BlockPos3 pos) {
        if (!editor.active()) switchTo(Tab.MACHINES);
        ui.setFocusedInputId(null);
        ui.setScrollOffset("wa_rows", 0);
        portEditor = true;
        controller = pos;
        portRows.clear();
        selectedPorts.clear();
        overrides.clear();
        var world = Minecraft.getMinecraft().theWorld;
        if (pos == null) {
            controllers = GtMachineInspector.controllers(world);
            for (var saved : rules.bindings().keySet()) controllers.putIfAbsent(saved, zhEn("未加载", "Unavailable"));
            portRows.addAll(controllers.keySet());
            BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
            if (feet != null) portRows.sort(java.util.Comparator.comparingDouble(p -> p.distSq(feet)));
            return;
        }
        choices = GtMachineInspector.portChoices(world, pos);
        openedBinding = rules.binding(pos);
        MultiblockBinding saved = editor.binding(pos);
        if (saved != null) {
            selectedPorts.putAll(saved.ports());
            overrides.addAll(saved.overrides());
        }
        WorldStation detected = StationRegistry.get().discoveredAt(pos);
        if (detected != null && choices != null) {
            for (var group : List.of(detected.inputBuses, detected.outputBuses, detected.inputHatches, detected.outputHatches))
                for (var port : group) {
                    var type = choices.ports().get(port);
                    if (type != null && !overrides.contains(type.kind())) selectedPorts.put(port, type);
                }
        }
        if (choices != null) portRows.addAll(choices.ports().keySet());
        for (var old : selectedPorts.keySet()) if (!portRows.contains(old)) portRows.add(old);
        portRows.sort(java.util.Comparator.comparingInt((BlockPos3 p) -> port(p).kind().ordinal())
                .thenComparingInt(p -> p.y).thenComparingInt(p -> p.x).thenComparingInt(p -> p.z));
    }

    private MultiblockBinding.Port port(BlockPos3 pos) {
        return choices == null ? selectedPorts.get(pos) : choices.ports().getOrDefault(pos, selectedPorts.get(pos));
    }

    private void savePorts(boolean clear) {
        var mc = Minecraft.getMinecraft();
        MultiblockBinding value = null;
        if (!clear) {
            if (!MultiblockBinding.complete(selectedPorts)) {
                changed(zhEn("至少选一个输入和一个输出", "Select an input and an output"));
                return;
            }
            var live = GtMachineInspector.portChoices(mc.theWorld, controller);
            if (choices == null || live == null || live.id() != choices.id()
                    || !live.ports().entrySet().containsAll(selectedPorts.entrySet())) {
                changed(zhEn("仓室已变化或受保护，请重新选择", "Ports changed or protected. Reselect them."));
                return;
            }
            if (overrides.isEmpty()) {
                changed(zhEn("仓室已自动识别，无需保存", "Ports already detected"));
                return;
            }
            var manual = new java.util.LinkedHashMap<BlockPos3, MultiblockBinding.Port>();
            selectedPorts.forEach((pos, port) -> { if (overrides.contains(port.kind())) manual.put(pos, port); });
            value = new MultiblockBinding(live.id(), manual, overrides);
        }
        if (editor.active()) {
            editor.correct(controller, openedBinding, value);
            changed(zhEn("已加入草稿，保存后生效", "Added to draft. Save to apply."));
        } else {
            if (com.gtnhrts.production.execution.TaskManager.get().hasWorkspaceOperations()) {
                changed(zhEn("设备仍在使用，请从产线编辑页暂存修正", "Devices busy. Stage changes in the line editor."));
                return;
            }
            if (!rules.applyCheckedBindings(Map.of(controller, new MultiblockBinding.Change(openedBinding, value)))) {
                changed(zhEn("仓室已变化或受保护，请重新选择", "Ports changed or protected. Select again."));
                return;
            }
            changed(clear ? zhEn("已恢复自动识别", "Automatic detection restored") : zhEn("仓室已修正", "Ports updated"));
        }
        leavePorts();
    }

    private void drawPorts() {
        ui.icon(x, y, 32, Icon.CHEVRON_LEFT, "text", zhEn("返回", "Back"), mx, my, this::leavePorts);
        boolean picking = controller == null;
        String title = picking ? zhEn("多方块仓室", "Multiblock list")
                : (choices == null ? zhEn("未加载", "Unavailable") : choices.name()) + " " + controller
                        + zhEn(" · 已选 ", " · Selected ") + selectedPorts.size();
        bold.draw(bold.trim(title, Math.max(0, w - (picking ? 40 : 120))), x + 38, y + 7, palette.ink);
        if (!picking) {
            if (editor.binding(controller) != null)
                ui.icon(x + w - 70, y, 32, Icon.TRASH, "text", zhEn("恢复自动识别", "Restore auto"), mx, my,
                        () -> confirm(zhEn("解除当前绑定？", "Remove binding?"), () -> savePorts(true)));
            ui.icon(x + w - 32, y, 32, editor.active() ? Icon.CHECK : Icon.SAVE, "primary",
                    editor.active() ? zhEn("加入草稿", "Use in draft") : zhEn("保存修正", "Save ports"),
                    mx, my, inThisWorld(() -> savePorts(false)));
        }
        list(y + 40, portRows.size(), picking ? zhEn("附近未发现多方块控制器", "No loaded controllers")
                : zhEn("未找到可用仓室，请检查结构和保护范围", "Check structure and protection rules"), (i, ry) -> {
            BlockPos3 pos = portRows.get(i);
            String label;
            boolean checked;
            Runnable click;
            if (picking) {
                label = controllers.get(pos);
                checked = rules.binding(pos) != null;
                if (checked) label += zhEn(" · 手动", " · Manual");
                click = inThisWorld(() -> openPorts(pos));
            } else {
                var port = port(pos);
                checked = selectedPorts.containsKey(pos);
                label = switch (port.kind()) {
                    case ITEM_IN -> zhEn("物品输入总线", "Item input bus");
                    case ITEM_OUT -> zhEn("物品输出总线", "Item output bus");
                    case FLUID_IN -> zhEn("流体输入仓", "Fluid input hatch");
                    case FLUID_OUT -> zhEn("流体输出仓", "Fluid output hatch");
                };
                label += overrides.contains(port.kind()) ? zhEn(" · 指定", " · Manual") : zhEn(" · 自动", " · Auto");
                boolean missing = choices == null || !choices.ports().containsKey(pos);
                if (missing || (checked && !port.equals(selectedPorts.get(pos)))) label += zhEn(" · 已失效", " · Invalid");
                int others = rules.otherBindingCount(controller, pos);
                if (!missing && others > 0) label += checked
                        ? zhEn(" · 共用 ×", " · Shared ×") + (others + 1)
                        : zhEn(" · 可共用，已绑定 ", " · Shareable, bound ×") + others;
                click = () -> {
                    overrides.add(port.kind());
                    if (checked) selectedPorts.remove(pos);
                    else selectedPorts.put(pos, port);
                    if (missing) portRows.remove(pos);
                };
            }
            textRow(label, pos.toString(), ry, w - 64, palette.ink);
            ui.addHit(x, ry, w - 46, 44, click, click);
            ui.icon(x + w - 42, ry + 6, 32, picking ? Icon.CHEVRON_RIGHT : checked ? Icon.CHECK : Icon.PLUS,
                    checked ? "on" : "text", label, mx, my, click);
        });
    }

    private record Group(StationRow first, String key, int count) {}
    private List<Group> display = List.of();
    private int removedCount;

    private void drawStations(boolean boxes) {
        boolean removed = view == View.REMOVED;
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        String key = tab + "/" + view + "/" + q;
        if (!key.equals(lastFilter)) {
            if (lastFilter != null) ui.setScrollOffset("wa_rows", 0);
            lastFilter = key;
            var groups = new java.util.LinkedHashMap<String, List<StationRow>>();
            var networks = StationRegistry.get().networkEntrances();
            var seen = new java.util.HashSet<BlockPos3>();
            removedCount = 0;
            for (var row : stations) {
                var st = row.station;
                if ((st.type == StationType.STORAGE) != boxes) continue;
                boolean hidden = rules.isRemovedHere(st.pos, boxes);
                seen.add(st.pos);
                seen.add(rules.chestPartner(st.pos));
                if (hidden) removedCount++;
                if (removed != hidden || !row.text.contains(q)) continue;
                String group = boxes || removed || !q.isEmpty() || st.type != StationType.GT_SINGLEBLOCK
                        || proxyByMachine.containsKey(st.pos) ? st.pos.toString() : st.machineId + "/" + st.tier + "/" + st.metaTileId;
                if (boxes && !removed && q.isEmpty() && networks.containsKey(st.pos))
                    group = "network/" + networks.get(st.pos);
                groups.computeIfAbsent(group, ignored -> new ArrayList<>()).add(row);
            }
            var result = new ArrayList<Group>();
            groups.forEach((id, group) -> {
                if (group.size() > 1) result.add(new Group(group.get(0), id, group.size()));
                if (group.size() == 1 || expanded.contains(id))
                    for (var row : group) result.add(new Group(row, id, 1));
            });
            for (var pos : rules.removedPositions(boxes)) {
                if (seen.contains(pos)) continue;
                removedCount++;
                if (!removed || !pos.toString().contains(q)) continue;
                WorldStation placeholder = WorldStation.storage(pos, zhEn("未加载的设备", "Unloaded device"));
                result.add(new Group(new StationRow(placeholder, Access.UNKNOWN, false, false, ""), "", 1));
            }
            display = result;
        }
        int control = w < 335 ? 96 : 118;
        ui.drawTextInputWithIcon(search, x, y, w - control - 8, 32, Icon.SEARCH);
        ui.drawButton(null, x + w - control, y, control, 32, removed ? zhEn("返回列表", "Back")
                        : zhEn("已移除 ", "Removed ") + removedCount, removed ? "on" : "ghost", mx, my,
                () -> show(removed ? View.DEVICES : View.REMOVED), null);
        var regions = removed ? rules.removedAreas(boxes) : List.<com.gtnhrts.world.PassiveBlacklistStore.Region>of();
        list(y + 42, display.size() + regions.size(), removed ? zhEn("没有已移除的设备", "Nothing removed")
                : zhEn("未找到设备。可刷新附近设备或检查范围。", "No devices. Refresh or check your area."), (index, ry) -> {
            if (index >= display.size()) {
                var area = regions.get(index - display.size());
                textRow(zhEn("已排除区域", "Excluded area"), StorageListRow.bounds(area), ry, w - 100, palette.ink);
                ui.drawButton(null, x + w - 84, ry + 7, 72, 30, zhEn("恢复", "Restore"), "ghost", mx, my,
                        inThisWorld(() -> { rules.setRemovedArea(area, boxes, false); rescan(); }), null);
                return;
            }
            var group = display.get(index);
            if (group.count == 1) { drawStation(group.first, ry, boxes, removed); return; }
            boolean open = expanded.contains(group.key);
            String name = boxes ? zhEn("同一 ME 网络的入口", "ME network terminals") : group.first.station.displayName;
            textRow(name + " × " + group.count, open ? zhEn("收起", "Collapse") : zhEn("展开查看", "Expand"),
                    ry, w - 64, palette.ink);
            Runnable toggle = () -> {
                if (open) expanded.remove(group.key);
                else expanded.add(group.key);
                lastFilter = null;
            };
            ui.addHit(x, ry, w - 44, 44, toggle, toggle);
            ui.icon(x + w - 42, ry + 7, 30, open ? Icon.CHEVRON_DOWN : Icon.CHEVRON_RIGHT, "text",
                    group.first.station.displayName, mx, my, toggle);
        });
    }

    private static boolean canConfigure(WorldStation station) {
        return station != null && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK
                || station.type == StationType.VANILLA_FURNACE);
    }

    private void drawStation(StationRow row, int ry, boolean box, boolean removed) {
        var station = row.station;
        var pos = station.pos;
        var proxy = proxyByMachine.get(pos);
        String state = accessLabel(row);
        if (removed) state = zhEn("已移除", "Removed");
        else if (row.available()) {
            if (!box && station.isUnderpowered()) state = zhEn("等待供能", "Needs power");
            else if (proxy != null) state = formatExternalIoBrief(proxy);
            else if (canConfigure(station) && Minecraft.getMinecraft().theWorld != null) {
                var world = Minecraft.getMinecraft().theWorld;
                state = world.blockExists(pos.x, pos.y, pos.z) && GtMachineInspector.isMachineActive(world.getTileEntity(pos.x, pos.y, pos.z))
                        ? zhEn("加工中", "Working") : zhEn("可用", "Ready");
            }
        }
        if (box && !removed) {
            BlockPos3 partner = rules.chestPartner(pos);
            state = ioPortOwner.getOrDefault(pos, ioPortOwner.getOrDefault(partner, state));
        }
        String detail = state + (WorldStation.isZeroWalkVirtualStorage(pos) ? "" : " · " + pos);
        int end = x + w - 10;
        int quick = end - 62;
        if (!removed && !box && canConfigure(station) && w >= 360) {
            quick -= 93;
            ui.drawButton(null, quick, ry + 7, 88, 30, proxy == null ? zhEn("设置产线", "Set up") : zhEn("编辑产线", "Edit line"),
                    "ghost", mx, my, inThisWorld(() -> editor.openMachine(station, proxy)), null);
        }
        textRow(station.displayName, detail, ry, Math.max(28, quick - x - 16), row.available() ? palette.ink : palette.muted);
        if (!removed) ui.addHit(x, ry, quick - x, 44, () -> stationMenu(row), () -> stationMenu(row));
        if (hover(x, ry, quick - x, 44)) ui.deferTooltip(station.displayName, detail, mx, my);
        ui.drawButton(null, end - 58, ry + 7, 58, 30, removed ? zhEn("恢复", "Restore") : zhEn("移除", "Remove"),
                "ghost", mx, my, inThisWorld(() -> {
                    if (rules.isRemovedHere(pos, box) != removed) return;
                    rules.setRemoved(List.of(pos), box, !removed);
                    changed(station.displayName + (!removed ? zhEn(" 已移除，可在已移除列表恢复", " removed")
                            : rules.isRemovedHere(pos, box) ? zhEn(" 仍有旧保护，已保留", " still has a saved restriction")
                            : zhEn(" 已恢复", " restored")));
                    if (removed) rescan();
                }), null);
    }

    private static String formatExternalIoBrief(ProductionLine pl) {
        int inN = pl.inputPorts.size();
        int outN = pl.outputPorts.size();
        String inText = inN > 0 ? zhEn("进×", "In×") + inN : zhEn("直进", "Direct-in");
        String outText = outN > 0 ? zhEn("出×", "Out×") + outN : zhEn("直出", "Direct-out");
        var parts = new ArrayList<String>();
        if (!pl.enabled) parts.add(zhEn("已暂停", "Paused"));
        if (!pl.setup.peers().isEmpty()) parts.add((1 + pl.setup.peers().size()) + zhEn(" 台", " machines"));
        if (inN + outN > 0) parts.add(inText + "/" + outText);
        if (!pl.setup.supplies().isEmpty()) parts.add(zhEn("常驻 ×", "Supplies ×") + pl.setup.supplies().size());
        if (pl.setup.circuit() >= 0) parts.add(zhEn("电路 #", "Circuit #") + pl.setup.circuit());
        if (!pl.setup.outputs().isEmpty()) parts.add(zhEn("指定产物", "Dedicated"));
        if (pl.setup.waste() != null) parts.add(zhEn("废液处理", "Waste"));
        return String.join(" · ", parts);
    }

    private String accessLabel(StationRow row) {
        return switch (row.reason) {
            case OUTSIDE_AREA -> zhEn("区外", "Outside");
            case MACHINE_DENIED, STORAGE_DENIED -> zhEn("已禁用", "Denied");
            case PROTECTED -> zhEn("受保护", "Protected");
            case LINE -> zhEn("产线专用", "Reserved");
            case NOT_LISTED -> zhEn("原有权限限制", "Saved restriction");
            case OUT_OF_RANGE -> zhEn("超范围", "Too far");
            case ATTACHMENT -> zhEn("附属受限", "Port blocked");
            case TRANSFER_DISABLED -> zhEn("禁存取", "Disabled");
            case WIRELESS_DISABLED -> zhEn("无线关闭", "Offline");
            case UNKNOWN -> zhEn("待确认", "Unknown");
            case ALLOWED -> row.fetch != row.deposit
                    ? (row.fetch ? zhEn("只取", "Take") : zhEn("只存", "Put")) : zhEn("可用", "Usable");
        };
    }

    private void stationMenu(StationRow row) {
        var st = row.station;
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        boolean box = st.type == StationType.STORAGE;
        options.add(LiquidWidgets.MenuOption.item(accessLabel(row) + " · " + st.pos, false, null));
        if (canConfigure(st)) options.add(action(zhEn("设置产线", "Set up production"), () ->
                editor.openMachine(st, proxyByMachine.get(st.pos))));
        if (st.type == StationType.GT_MULTIBLOCK) {
            options.add(action(zhEn("修正仓室", "Adjust ports"), () -> openPorts(st.pos)));
            options.add(action(zhEn("点选多联仓室", "Pick linked ports"), () ->
                    beginPick(UnifiedBindDraft.multiblockForController(Minecraft.getMinecraft().theWorld, st.pos))));
        }
        if (st.pos.equals(rules.disposalTank()))
            options.add(action(zhEn("解除旧废液罐绑定", "Unbind legacy waste tank"), () -> rules.setDisposalTank(null)));
        if (box) {
            if (row.fetch) options.add(action(zhEn("查看已知库存", "Show observed stock"), () -> showStock(st)));
            if (!WorldStation.isZeroWalkVirtualStorage(st.pos) && ioPortOwner.get(st.pos) == null) {
                options.add(action(zhEn("设为产线输出", "Use as line output"), () -> editor.startAtOutput(st.pos)));
            }
            if (rules.transferMode(st.pos) != TransferMode.DEFAULT)
                options.add(action(zhEn("解除旧存取限制", "Remove previous transfer restriction"), () ->
                        storage.setTransferMode(st.pos, TransferMode.DEFAULT)));
        }
        if (row.reason == Access.NOT_LISTED)
            options.add(action(zhEn("允许使用此设备", "Allow this device"), () -> {
                if (box) storage.addWhitelistBlock(st.pos);
                else rules.setMachineRule(st.pos, MachineRule.WHITELIST);
            }));
        if (!WorldStation.isZeroWalkVirtualStorage(st.pos)) {
            options.add(action(zhEn("定位并高亮", "Locate"), () -> {
                var p = st.pos;
                var mc = Minecraft.getMinecraft();
                ProjectionRenderer.locate(mc, "device" + p, new com.gtnhrts.world.PassiveBlacklistStore.Region(
                        st.displayName, p.x, p.y, p.z, p.x, p.y, p.z), true);
                if (mc.currentScreen instanceof LiquidCommanderScreen screen) screen.requestAnimatedClose();
            }));
            options.add(action(zhEn("前往此处", "Walk here"), () -> toast.accept(RtsUiApi.crafting().walkToStation(st.pos).message)));
            if (canConfigure(st) && row.available() && !proxyByMachine.containsKey(st.pos)) options.add(action(zhEn("清理机器", "Clean machine"),
                    () -> toast.accept(RtsUiApi.crafting().cleanupMachine(st.pos).message)));
        }
        popup(st.displayName, options);
    }

    private void showStock(WorldStation station) {
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        var inventories = StationRegistry.get().getStorageContentsSnapshot();
        var stock = inventories.get(station.pos);
        var partner = rules.chestPartner(station.pos);
        if (stock == null && partner != null) stock = inventories.get(partner);
        if (stock != null) stock.entrySet().stream().sorted(Map.Entry.<com.gtnhrts.production.recipe.ItemKey, Integer>comparingByValue().reversed())
                .limit(100).forEach(e -> options.add(LiquidWidgets.MenuOption.item(e.getKey().displayName
                        + " × " + e.getValue() + (e.getKey().isFluid() ? " L" : ""), false, null)));
        if (options.isEmpty()) options.add(LiquidWidgets.MenuOption.item(
                zhEn("暂无读数，请在终端巡查仓库", "No data. Scan storage in the terminal."), false, null));
        popup(station.displayName, options);
    }
}
