package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.ProductionLineUiApi;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.api.ui.UnifiedBindDraft;
import com.gtnhrts.building.projection.ProjectionRenderer;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
import com.gtnhrts.production.lines.ProductionLine;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.StockCheckReport;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.StationDiagnostics;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.widgets.layout.Flow;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.screen.DeviceCatalog.Category;
import com.gtnhrts.ui.screen.DeviceCatalog.Device;
import com.gtnhrts.ui.screen.DeviceCatalog.Group;
import com.gtnhrts.ui.screen.DeviceCatalog.State;
import com.gtnhrts.ui.screen.StorageListRow.Kind;
import com.gtnhrts.ui.screen.StorageContents.Status;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.MultiblockBinding;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.Access;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import com.gtnhrts.world.StorageAccessConfig.WorkArea;
import com.gtnhrts.world.StorageAccessConfig.RemovedArea;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.compat.ServerUtilitiesClaims;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Selection, drawer visibility, group navigation and batch checks are independent. */
final class WorkAreaPage {
    enum Tab { MACHINES, STORAGE, AREAS, STATUS }
    private enum View { DEVICES, REMOVED, BASES, LEGACY, BLOCKED_AREAS }
    private View view = View.DEVICES;
    private final FacilityEditor editor;
    private final Map<Tab, DeviceBrowser> active = new java.util.EnumMap<>(Tab.class);
    private final Map<Tab, DeviceBrowser> removedBrowsers = new java.util.EnumMap<>(Tab.class);
    private View previousView = View.DEVICES;
    private boolean listsFromBases;

    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Consumer<UnifiedBindDraft> startUnifiedBinding;
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private final StorageUiApi storage = StorageUiApi.get();
    private final ProductionLineUiApi lineApi = RtsUiApi.lines();

    private Tab tab = Tab.MACHINES;
    private StorageListRow renaming;
    private RemovedArea editingArea;
    private List<RemovedArea> blockedAreas = List.of();
    private List<String> blockedCounts = List.of();
    private LiquidWidgets.TextInput rename;
    private LiquidWidgets.TextInput priorityInput;
    private StorageOptionsEditor storageEditor;
    private final Map<String, String> lineStates = new HashMap<>();
    private final Map<BlockPos3, String> stationNames = new HashMap<>();
    private final Map<BlockPos3, ProductionLine> proxyByMachine = new HashMap<>();
    private final Map<BlockPos3, String> ioPortOwner = new HashMap<>();
    private LiquidWidgets.TextInput search;
    private List<WorkArea> areas = List.of();
    private List<ProductionLine> allLines = List.of();
    private List<ProductionLine> removedLines = List.of();
    private List<StorageListRow> marks = List.of();
    private List<String> areaCounts = List.of();
    private List<Device> stations = List.of();
    private String worldId, lastFilter;
    private int revision, locateRevision;
    private long refreshAt, scanAfter;
    private boolean scanning, showingRecords;
    private int mx, my;
    private DeviceDrawer<String> activeLine = new DeviceDrawer<>(), removedLine = new DeviceDrawer<>();
    private DeviceSelection batch;
    private boolean narrow;
    private List<ProductionLine> found = List.of();
    private long nextStock;
    private BlockPos3 stockPos;
    private Device stockDevice;
    private Status stockStatus = Status.UNCHECKED;
    private boolean stockLowerBound;
    private List<Map.Entry<ItemKey, Integer>> stock = List.of();
    private record Ports(BlockPos3 controller, Object choices, List<BlockPos3> positions,
                         Object selected, Object overrides, int revision) {}
    private record AreaView(View view, Object areas, Object counts, Object restrictions, StorageListRow rename, int revision) {}
    private record PageKey(Tab tab, View view, String query, Object displayed, Object selected, int revision, int locateRevision,
                           boolean detailOpen, int checked, int archived, boolean scanning, String claims, Object draft) {}

    WorkAreaPage(LiquidWidgets ui, Consumer<String> toast,
                 Consumer<UnifiedBindDraft> startUnifiedBinding) {
        this.ui = ui;
        this.toast = toast;
        this.startUnifiedBinding = startUnifiedBinding;
        editor = new FacilityEditor(ui, toast, this::beginPick, this::openPorts, this::areaSaved);
    }

    boolean drop(com.gtnhrts.production.recipe.ItemKey key) { return editor.drop(key); }
    boolean back() {
        if (storageEditor != null) { closeStorageOptions(); return true; }
        if (batch != null) { batch = null; return true; }
        if (renaming != null) { cancelRename(); return true; }
        if (view == View.BASES || view == View.LEGACY || view == View.BLOCKED_AREAS) {
            show(view == View.LEGACY && listsFromBases && !areas.isEmpty() ? View.BASES : previousView);
            return true;
        }
        if (portEditor) { leavePorts(); return true; }
        // 右栏和同型号分组属于浏览页，Esc 交给主窗口关闭。收起和退组使用各自的按钮。
        return editor.active() && editor.back();
    }

    void registerInputs() {
        editor.registerInputs();
        priorityInput = ui.registerInput("wa_priority", "", storageEditor == null ? "0" : priorityInput.placeholder, 32);
        rename = ui.registerInput("wa_rename", "", zhEn("规则名称", "Rule name"), 36);
        rename.onEnter = this::saveRename;
        search = ui.registerInput("wa_search", "", searchHint(), 60);
    }

    private String searchHint() {
        return tab == Tab.AREAS ? zhEn("搜产线名 / 拼音 / 坐标", "Line / pinyin / position")
                : tab == Tab.STORAGE ? zhEn("搜设备、流体或坐标", "Device, fluid or coordinates")
                : zhEn("搜设备或坐标", "Device or coordinates");
    }

    boolean confirmDiscard(Runnable after) { return editor.confirmDiscard(after); }

    void open(String target) {
        if (confirmDiscard(() -> open(target))) return;
        switchTo(switch (target) {
            case "status" -> Tab.STATUS;
            case "storage", "filter" -> Tab.STORAGE;
            case "areas", "lists", "diag", "lines", "passive" -> Tab.AREAS;
            default -> Tab.MACHINES;
        });
        if ("lists".equals(target) || "diag".equals(target)) show(View.LEGACY);
        if ("faults".equals(target)) {
            browser().filter(DeviceCatalog.Filter.ALL.toggleIssues());
            restoreSearch();
        }
    }

    void locate(WorldStation station) {
        if (confirmDiscard(() -> locate(station))) return;
        switchTo(station.type == StationType.STORAGE ? Tab.STORAGE : Tab.MACHINES);
        if (rules.isRemovedHere(station.pos, tab == Tab.STORAGE)) view = View.REMOVED;
        browser().locate(station.pos);
        locateRevision++; // A repeated jump after scrolling must remount the grid even if the selection is unchanged.
        restoreSearch();
        ui.setScrollOffset("workspace_info", 0);
    }

    Tab selectedTab() { return tab; }
    boolean showingStatus() { return tab == Tab.STATUS; }

    void switchTo(Tab target) {
        if (target == null) target = Tab.MACHINES;
        view = View.DEVICES;
        editor.close();
        previousView = View.DEVICES;
        closeStorageOptions();
        tab = target;
        resetBrowsing();
        lastFilter = null;
        ui.setScrollOffset("workspace_list", 0);
        portEditor = false;
        controller = null;
        cancelRename();
        restoreSearch();
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
    }

    private DeviceBrowser browser() {
        boolean removed = view == View.REMOVED;
        return (removed ? removedBrowsers : active).computeIfAbsent(tab, t -> new DeviceBrowser(t == Tab.STORAGE, removed));
    }

    private void restoreSearch() {
        if (search == null) return;
        search.placeholder = searchHint();
        search.value = tab == Tab.AREAS ? "" : browser().filter().query();
        search.syncCaret();
        ui.setFocusedInputId(null);
    }

    private DeviceDrawer<String> lines() {
        return view == View.REMOVED ? removedLine : activeLine;
    }

    private DeviceDrawer<?> drawer() {
        return tab == Tab.AREAS ? lines() : browser().drawer;
    }

    private boolean detailOpen() {
        return !showingRecords && batch == null && drawer().open();
    }

    private void hideDetail() {
        drawer().hide();
        if (tab != Tab.AREAS) browser().clearGesture();
        clearStock();
    }

    private void resetBrowsing() {
        batch = null;
        if (tab != Tab.AREAS) browser().clearGesture();
        clearStock();
    }

    private void refresh() {
        boolean busy = ClientWarmupManager.get().isStationScanPending();
        long now = System.currentTimeMillis();
        if (now < refreshAt && scanning == busy && revision == rules.getRevision()) return;
        rules.ensureLoadedCurrent();
        ProductionLineStore.get().ensureLoadedCurrent();
        if (worldId != null && !worldId.equals(rules.worldId())) {
            clearStock();
            ui.closePopup();
            active.clear();
            removedBrowsers.clear();
            activeLine = new DeviceDrawer<>();
            removedLine = new DeviceDrawer<>();
            switchTo(Tab.MACHINES);
        }
        worldId = rules.worldId();
        scanning = busy;
        refreshAt = now + 850;
        if (revision != rules.getRevision()) {
            clearStock();
        }
        areas = rules.getWorkAreas();
        blockedAreas = rules.removedAreaRules();
        allLines = ProductionLineStore.get().forEditing();
        removedLines = tab == Tab.AREAS ? lineApi.getRemovedLines() : List.of();
        marks = StorageListRow.all(storage, rules);
        marks.sort(java.util.Comparator.comparing(row -> row.region() == null));
        revision = rules.getRevision();

        BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
        if (!busy && !editor.active() && feet != null && now >= scanAfter && ServerUtilitiesClaims.blockedReason().isEmpty()
                && !com.gtnhrts.production.execution.TaskManager.get().terminalBusy()) {
            scanAfter = now + 10_000L;
            if (!StationRegistry.get().hasRecentStationScan(feet)) rescan();
        }
        if (!busy && tab == Tab.MACHINES) {
            StationRegistry.get().refreshSyncedMachines(Minecraft.getMinecraft().theWorld, feet);
        }
        lineStates.clear();
        stationNames.clear();
        var registry = StationRegistry.get();
        boolean records = tab != Tab.AREAS && view == View.DEVICES && ServerUtilitiesClaims.waitingForSync();
        if (records && !showingRecords) {
            batch = null;
            clearStock();
            ui.closePopup();
        }
        showingRecords = records;
        // 历史行只进入展示模型，不注册为设备或仓储入口。
        var discovered = new ArrayList<>(records ? ServerUtilitiesClaims.lastDevices() : registry.getWorkspaceDevices(feet));
        WorldStation wireless = registry.discoveredAt(WorldStation.AE2_WIRELESS_POS);
        if (!records && wireless != null) discovered.add(wireless);
        var networks = registry.networkEntrances();
        var mc = Minecraft.getMinecraft();
        var rows = new ArrayList<Device>();
        for (WorldStation station : discovered) {
            if (station.naturalWater) continue;
            var pos = station.pos;
            stationNames.put(pos, station.displayName);
            boolean box = station.type == StationType.STORAGE;
            if (records) {
                if (!rules.isRemovedHere(pos, box))
                    rows.add(new Device(station, DeviceIcons.category(station, null, null, null), Access.OUT_OF_RANGE,
                            false, false, null, null, State.UNKNOWN, ""));
                continue;
            }
            var partner = box ? rules.chestPartner(pos) : null;
            var network = box ? networks.get(pos) : null;
            Access access = rules.stationAccess(station, feet);
            if (access == Access.ALLOWED && station.type == StationType.GT_MULTIBLOCK
                    && !GtMachineInspector.bindingLive(mc.theWorld, pos)) access = Access.ATTACHMENT;
            boolean fetch = box && rules.isStorageReadable(pos, feet);
            boolean deposit = box && rules.isStorageWritable(pos, feet);
            if (box && access == Access.ALLOWED && !fetch && !deposit) access = Access.TRANSFER_DISABLED;
            boolean removed = rules.isRemovedHere(pos, box);
            String alias = rules.blockLabel((box ? removed ? Kind.BLACKLIST : Kind.WHITELIST
                    : removed ? Kind.MACHINE_DENY : Kind.MACHINE_ALLOW).list, pos);
            var fluid = tab == Tab.STORAGE && view == View.DEVICES && fetch && !removed && network == null && partner == null
                    && station == registry.discoveredAt(pos) ? StorageContents.preview(registry.singleFluidDetails(pos, feet)) : null;
            rows.add(new Device(station, DeviceIcons.category(station, mc.theWorld, partner, network),
                    access, fetch, deposit, partner, network, activity(mc, station, access, removed), alias, fluid,
                    DeviceIcons.model(station, mc.theWorld),
                    box && !removed && rules.transferMode(pos) == StorageAccessConfig.TransferMode.DISABLED));
        }
        stations = DeviceCatalog.distinct(rows);

        proxyByMachine.clear();
        ioPortOwner.clear();
        for (ProductionLine line : allLines) {
            if (line.machinePos != null) proxyByMachine.put(line.machinePos, line);
            for (var peer : line.setup.peers()) proxyByMachine.put(peer, line);
            String title = lineTitle(line);
            for (var port : line.inputPorts) if (!port.isAe2()) ioPortOwner.put(port.pos,
                    (port.tank ? zhEn("进料罐 · ", "Input tank · ") : zhEn("进料箱 · ", "Input chest · ")) + title);
            for (var port : line.outputPorts) if (!port.isAe2()) ioPortOwner.put(port.pos,
                    (port.tank ? zhEn("出料罐 · ", "Output tank · ") : zhEn("出料箱 · ", "Output chest · ")) + title);
            for (var pos : line.bufferChests) ioPortOwner.put(pos, zhEn("缓冲箱 · ", "Buffer · ") + title);
        }

        if (view == View.BLOCKED_AREAS) blockedCounts = blockedAreas.stream().map(area -> {
            int machines = 0, boxes = 0;
            for (var row : stations) {
                if (!area.region().contains(row.station().pos) && !area.region().contains(row.partner())) continue;
                if (row.storage()) boxes++;
                else machines++;
            }
            return machines + zhEn(" 台机器 · ", " machines · ") + boxes + zhEn(" 个容器", " containers");
        }).toList();
        areaCounts = areas.stream().map(area -> {
            int devices = 0, boxes = 0;
            for (var row : stations) {
                if (!area.region().contains(row.station().pos)) continue;
                if (row.storage()) boxes++;
                else devices++;
            }
            return switch (area.scope()) {
                case MACHINES -> devices + zhEn(" 台机器", " stations");
                case STORAGE -> boxes + zhEn(" 个容器", " containers");
                case BOTH -> devices + zhEn(" 台机器  ·  ", " stations  ·  ") + boxes + zhEn(" 个容器", " containers");
            };
        }).toList();

        if (tab != Tab.AREAS) {
            boolean boxes = tab == Tab.STORAGE;
            var seen = new java.util.HashSet<BlockPos3>();
            for (var row : stations) if (row.storage() == boxes) {
                seen.add(row.station().pos);
                seen.add(row.partner());
            }
            for (var pos : rules.removedPositions(boxes)) {
                var known = registry.discoveredAt(pos);
                if (!seen.add(pos) || known != null && known.naturalWater) continue;
                var partner = boxes ? rules.chestPartner(pos) : null;
                if (partner != null && !seen.add(partner)) continue;
                var placeholder = new WorldStation(pos, boxes ? StationType.STORAGE : StationType.GT_SINGLEBLOCK,
                        "", zhEn("设备未加载", "Unloaded device"), 0, -1, -1);
                stations.add(new Device(placeholder, boxes ? Category.STORAGE : Category.OTHER, Access.UNKNOWN,
                        false, false, partner, null, State.REMOVED, ""));
            }
        }
        lastFilter = null;
    }

    private State activity(Minecraft mc, WorldStation station, Access access, boolean removed) {
        if (removed) return State.REMOVED;
        if (access == Access.ATTACHMENT || access == Access.UNKNOWN && station.inspectionFailed()) return State.FAULT;
        if (access != Access.ALLOWED) return State.RESTRICTED;
        if (station.isUnderpowered()) return State.FAULT;
        if (tab == Tab.MACHINES && (canConfigure(station) || station.type == StationType.RAILCRAFT_COKE_OVEN
                || station.type == StationType.ENDER_IO)) {
            Boolean running = MachineStatusPage.activity(mc, station);
            if (running == null) return State.UNKNOWN;
            if (running) return State.RUNNING;
        }
        return State.READY;
    }

    Object prepare(int mouseX, int mouseY, int width, MachineStatusPage status) {
        mx = mouseX;
        my = mouseY;
        narrow = width < 600;
        if (showingStatus()) return status.layoutKey();
        refresh();
        if (storageEditor != null) return storageEditor.key();
        if (view == View.BLOCKED_AREAS)
            return new AreaView(view, blockedAreas, blockedCounts, editingArea, renaming, revision);
        if (view == View.BASES || view == View.LEGACY)
            return new AreaView(view, areas, areaCounts, marks, renaming, revision);
        if (portEditor) return new Ports(controller, choices, List.copyOf(portRows), Map.copyOf(selectedPorts),
                java.util.Set.copyOf(overrides), revision);
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        boolean devices = tab != Tab.AREAS;
        if (!editor.active() && !portEditor && (view == View.DEVICES || view == View.REMOVED)) {
            if (devices) {
                browser().prepare(stations, q);
                var result = browser().result();
                Device selected = browser().selection();
                if (batch != null) batch.retainDevices(result.tiles());
                if (tab == Tab.STORAGE && detailOpen() && view == View.DEVICES) refreshStock(selected);
            } else if (lastFilter == null || !lastFilter.equals(q)) {
                if (lastFilter != null) ui.setScrollOffset("workspace_list", 0);
                lastFilter = q;
                found = (view == View.REMOVED ? removedLines : allLines).stream()
                        .filter(line -> DeviceCatalog.matches(line.name + " " + line.getAnchorPos(), q)).toList();
                String selected = lines().selected();
                if (selected != null && found.stream().noneMatch(line -> line.id.equals(selected))) lines().clear();
                if (batch != null) batch.retainLines(found);
            }
        }
        var draft = editor.active() ? editor.prepare(mx, my) : null;
        Object displayed = devices && !editor.active()
                ? List.of(browser().result(), browser().filter(), stock, stockStatus, stockLowerBound) : found;
        return new PageKey(tab, view, q, displayed,
                drawer().selected(), revision, locateRevision, detailOpen(), batch == null ? -1 : batch.revision(),
                removedLines.size(), scanning, ServerUtilitiesClaims.workspaceStatus(), draft);
    }

    private void clearStock() {
        stock = List.of();
        stockPos = null;
        stockDevice = null;
        stockStatus = Status.UNCHECKED;
        stockLowerBound = false;
        nextStock = 0;
    }

    private void refreshStock(Device selected) {
        if (selected == null) {
            clearStock();
            return;
        }
        var pos = selected.station().pos;
        long now = System.currentTimeMillis();
        // A refreshed row may refer to a different tank or network at the same coordinates.
        if (stockDevice == selected && pos.equals(stockPos) && now < nextStock) return;
        stockDevice = selected;
        stockPos = pos;
        nextStock = now + 1100L;
        var registry = StationRegistry.get();
        if (!DeviceAccess.canInspect(selected, registry.discoveredAt(pos), rules.chestPartner(pos),
                registry.networkEntrances().get(pos))) {
            stock = List.of();
            stockStatus = Status.RESTRICTED;
            stockLowerBound = false;
            return;
        }
        com.gtnhrts.world.WorkshopObservations.get().checkStorage(pos);
        var details = registry.storageDetails(pos, RtsUiApi.world().getPlayerFeet());
        stockStatus = Status.of(details);
        stockLowerBound = details.lowerBound();
        stock = details.contents().entrySet().stream()
                .sorted(Map.Entry.<ItemKey, Integer>comparingByValue().reversed()).toList();
    }

    static CommanderBounds deviceList(CommanderBounds body, boolean split) {
        int drawer = split ? Math.max(304, Math.min(386, Math.round(body.w() * .43f))) + CommanderBounds.GAP : 0;
        return body.below(28 + CommanderBounds.TOOL_GAP).before(drawer);
    }

    private void toolbar(CommanderWidgets k, CommanderBounds bar, boolean lines, boolean removed) {
        int count = lines ? found.size() : browser().result().count();
        if (batch != null) {
            int checked = batch.size();
            boolean all = count > 0 && checked == count;
            int cancel = bar.w() < 340 ? 48 : 80;
            int toggle = bar.w() < 410 ? 80 : 116;
            k.button(bar.left(cancel), zhEn("取消", "Cancel"), Icon.CLOSE, Style.TEXT,
                    zhEn("退出多选", "Cancel selection"), () -> batch = null);
            k.button(bar.after(cancel + 4).left(toggle), all ? zhEn("取消全选", "Clear") : zhEn("全选", "Select all"),
                    Icon.CHECK, Style.OUTLINE, zhEn("仅当前筛选结果", "Filtered results only") + " × " + count,
                    count == 0 ? null : () -> {
                        if (lines) batch.selectLines(all ? List.of() : found);
                        else batch.selectDevices(all ? List.of() : browser().result().tiles());
                    });
            var rest = bar.after(cancel + toggle + 8);
            String operation = lines ? (removed ? zhEn("批量还原", "Restore") : zhEn("批量删除", "Delete"))
                    : (removed ? zhEn("批量解除拉黑", "Unblock") : zhEn("批量拉黑", "Blacklist"));
            String label = operation + " × " + checked;
            k.button(rest.right(146), label, null, removed ? Style.PRIMARY : Style.DANGER, label,
                    checked == 0 ? null : inThisWorld(() -> {
                        if (lines) confirmLines(batch.lines(), !removed);
                        else confirmDevices(batch.devices(), !removed);
                    }));
            if (!removed && tab == Tab.STORAGE) {
                var settings = rest.before(150).right(142);
                k.button(settings, settings.w() < 94 ? zhEn("用途", "Use") : zhEn("用途与优先级", "Use and priority"),
                        Style.OUTLINE, checked == 0 ? null : inThisWorld(() -> openStorageOptions(batch.devices())));
            } else if (rest.w() > 300) {
                String hint = lines ? zhEn("点选产线", "Select lines")
                        : zhEn("点选设备或整组", "Select devices or groups");
                k.paint(rest.before(152), (w,h,over) -> text(hint, 4, 0, w - 8, h, 12, k.colors.muted));
            }
            return;
        }
        int actionWidth = bar.w() >= 560 ? 78 : bar.w() >= 396 ? 58 : 32;
        int primaryWidth = !removed && bar.w() >= 520 ? 100 : actionWidth;
        int slots = 36 + actionWidth + (!removed ? primaryWidth + 4 : 0) + (!lines ? actionWidth + 4 : 0);
        tabs(k, bar.before(slots + 6));
        var actions = bar.right(slots);
        if (showingRecords) {
            k.paint(actions, (w,h,over) -> {
                center(ServerUtilitiesClaims.workspaceStatus(), 0, 0, w, h, 12, k.colors.trmWarn());
                if (over) k.tooltip(ServerUtilitiesClaims.blockedReason());
            });
            return;
        }
        k.mouseButton(actions.left(32), "", Icon.REFRESH, Style.TEXT,
                (scanning ? zhEn("正在查找设备 · ", "Scanning · ") : "")
                        + zhEn("左键刷新设备 · 右键原地检查库存或查看上次结果",
                        "Left: refresh devices · Right: check stock in place or see last results"),
                mouse -> {
                    if (mouse == 0 && claimsReady()) rescan();
                    if (mouse == 1) checkStock(mx, my);
                });
        actions = actions.after(36);
        if (!removed) {
            if (tab == Tab.STORAGE)
                k.button(actions.left(primaryWidth), zhEn("仓储设置", "Storage"), Icon.SETTINGS, Style.OUTLINE,
                        zhEn("只用指定仓储、工具归还和副产物归仓", "Storage access and returns"),
                        inThisWorld(() -> {
                            if (Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen)
                                screen.openStorageSettings();
                        }));
            else k.button(actions.left(primaryWidth), lines ? zhEn("新建产线", "New line") : zhEn("绑定机器", "Bind"),
                    lines ? Icon.PLUS : Icon.MODE_LINK, Style.OUTLINE,
                    lines ? zhEn("新建产线", "New line") : zhEn("点选绑定机器", "Pick a machine to bind"),
                    inThisWorld(lines ? this::newLineMenu : editor::selectMachine));
            actions = actions.after(primaryWidth + 4);
        }
        if (!lines) {
            var op = RegionAction.devices(tab == Tab.STORAGE, !removed);
            k.mouseButton(actions.left(actionWidth), removed ? zhEn("解除拉黑", "Unblock") : zhEn("拉黑", "Blacklist"),
                    removed ? Icon.UNLOCK : Icon.LOCK, Style.OUTLINE,
                    op.label() + zhEn(" · 左键逐个选择，右键框选区域", " · Left: pick devices · Right: select area")
                            + (removed ? "" : zhEn("（含以后放置的同类设备）", " including future devices")),
                    mouse -> { if (mouse == 0 || mouse == 1) inThisWorld(() -> pickDevices(op, mouse == 1)).run(); });
        }
        k.button(actions.right(actionWidth), zhEn("多选", "Select"), Icon.CHECK, Style.OUTLINE,
                lines ? (removed ? zhEn("批量还原产线", "Restore selected lines") : zhEn("批量删除产线", "Delete selected lines"))
                        : (removed ? zhEn("选中多项后解除拉黑", "Unblock selected devices") : zhEn("选中多项后拉黑", "Blacklist selected devices")),
                count == 0 ? null : () -> {
                    batch = new DeviceSelection();
                    if (!lines) browser().clearGesture();
                });
    }

    private void tabs(CommanderWidgets k, CommanderBounds bar) {
        k.tabs(bar.left(410), new String[]{zhEn("机器", "Machines"), zhEn("仓储", "Storage"),
                zhEn("产线", "Lines"), zhEn("运行状态", "Activity")},
                new Icon[]{Icon.MACHINE, Icon.STORAGE, Icon.LINES, Icon.TASK}, tab.ordinal(),
                i -> { if (i != tab.ordinal()) switchTo(Tab.values()[i]); });
    }

    void build(CommanderWidgets k, MachineStatusPage status, Runnable more) {
        if (showingStatus()) {
            tabs(k, k.body.top(28));
            status.build(k, k.body.below(28 + CommanderBounds.TOOL_GAP), s -> locate(s.station),
                    () -> switchTo(Tab.MACHINES), more);
            return;
        }
        if (storageEditor != null) { storageEditor.build(k); return; }
        if (view == View.BASES || view == View.LEGACY || view == View.BLOCKED_AREAS) { limits(k); return; }
        if (portEditor) { ports(k); return; }
        if (editor.active()) { editor.build(k); return; }
        var b = k.body;
        boolean lines = tab == Tab.AREAS;
        boolean boxes = tab == Tab.STORAGE;
        boolean removed = view == View.REMOVED;
        toolbar(k, b.top(28), lines, removed);
        boolean detailOpen = detailOpen();
        var selectedLine = lines().selected();
        var selectedDevice = lines ? null : browser().drawer.selected();
        boolean split = !narrow && detailOpen;
        var column = deviceList(b, split && !lines);
        b = b.below(28 + CommanderBounds.TOOL_GAP);
        if (split && lines) column = column.left(Math.min(370, b.w() * 38 / 100));
        var info = split ? b.after(column.w() + CommanderBounds.GAP) : b;
        if (!narrow || !detailOpen) k.section(column);
        if (detailOpen) k.section(info);
        if (detailOpen) {
            if (lines) k.button(info.top(26).left(112), narrow ? zhEn("返回", "Back") : zhEn("收起", "Hide"),
                    narrow ? Icon.CHEVRON_LEFT : Icon.CLOSE, Style.TEXT, null, this::hideDetail);
            else stepDevice(k, info.top(26));
            info = info.below(26 + CommanderBounds.TOOL_GAP);
        }
        if (!narrow || !detailOpen) {
            if (lines) {
                var field = column.top(29);
                k.content(field, (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(search, x, y, w, h, Icon.SEARCH));
                var list = column.below(33);
                if (batch == null && (removed || !removedLines.isEmpty())) {
                    k.button(list.bottom(26).right(128), removed ? zhEn("返回产线", "Back to lines")
                                    : zhEn("已删除 ", "Deleted ") + removedLines.size(),
                            Style.TEXT, () -> show(removed ? View.DEVICES : View.REMOVED));
                    list = list.above(30);
                }
                if (found.isEmpty()) {
                    boolean noLines = search.value.isBlank();
                    var caption = list.below(Math.max(0, (list.h() - 28) / 2)).top(28);
                    k.illustration(list.top(caption.y() - list.y() - 8), noLines
                            ? com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_LINES
                            : com.gtnhrts.ui.glass.RtsPixelIcons.PixelIcon.EMPTY_SEARCH);
                    empty(k, caption, !noLines ? zhEn("没找到匹配的产线", "No matching lines")
                            : removed ? zhEn("没有已删除的产线", "No deleted lines") : zhEn("还没有产线", "No production lines yet"));
                } else {
                    int width = list.w() - 8;
                    k.list("workspace_list", list, found.size(), i -> lineRow(k, found.get(i), width, UiDensity.current().line));
                }
            } else {
                var grid = batch == null ? column.above(26 + CommanderBounds.TOOL_GAP) : column;
                int header = batch == null && !showingRecords ? browser().summaryHeight(grid) : 0;
                if (header > 0) {
                    summary(k, grid.top(header - CommanderBounds.TOOL_GAP), browser().result().find(selectedDevice));
                    grid = grid.below(header);
                }
                browser().build(k, grid, search, batch == null ? selectedDevice : null, detailOpen,
                        this::describe, this::select, batch == null ? null : batch::selectedCount);
                if (batch == null) deviceFooter(k, column.bottom(26), boxes, removed);
            }
        }
        if (!detailOpen) return;
        if (lines) {
            for (var line : found) if (line.id.equals(selectedLine)) {
                lineDetail(k, info, line);
                return;
            }
        } else {
            var result = browser().result();
            var overview = result.overview(selectedDevice);
            if (overview != null) {
                modelDetail(k, info, overview);
                return;
            }
            Device selected = result.find(selectedDevice);
            if (selected != null) {
                deviceDetail(k, info, selected, boxes, removed);
                return;
            }
        }
        empty(k, info, lines ? zhEn("选择一条产线查看详情", "Select a line") : zhEn("选择设备查看详情", "Select a device"));
    }

    private void summary(CommanderWidgets k, CommanderBounds area, Device row) {
        if (row == null) {
            boolean boxes = tab == Tab.STORAGE;
            String title = boxes ? zhEn("选择仓储", "Select storage") : zhEn("选择机器", "Select a machine");
            String hint = view == View.REMOVED ? zhEn("右键解除拉黑，也可多选", "Right-click to unblock or select multiple")
                    : browser().result().tiles().stream().anyMatch(group -> !group.single())
                    ? zhEn("左键看详情，再点同一组查看单台", "Click for details, click the group again for individual devices")
                    : zhEn("左键看详情，右键打开菜单", "Click for details, right-click for actions");
            k.paint(area, (w,h,over) -> {
                com.gtnhrts.ui.glass.RtsIcons.draw(boxes ? Icon.STORAGE : Icon.MACHINE, 20, h / 2d, 26, k.colors.muted);
                strong(title, 42, 2, w - 42, 22, 13, k.colors.ink);
                text(hint, 42, 22, w - 42, 20, 11, k.colors.muted);
                rect(0, h - 1, w, 1, 0, k.colors.trmHairline());
                if (over) ui.deferTooltip(title, hint, mx, my);
            });
            return;
        }
        var station = row.station();
        var pos = station.pos;
        var group = browser().result().containing(pos);
        boolean many = group != null && group.count() > 1;
        boolean real = !WorldStation.isZeroWalkVirtualStorage(pos);
        var left = area;
        if (real && row.identified()) {
            k.icon(left.right(32).inset(0, 7), Icon.TARGET, zhEn("定位", "Locate"),
                    inThisWorld(() -> LineDiagram.locate(station.displayName, pos)));
            left = left.before(36);
        }
        if (many && left.w() >= 282) {
            var steps = left.right(108).inset(0, 8);
            k.icon(steps.left(28), Icon.CHEVRON_LEFT, zhEn("上一台 · ←", "Previous · ←"),
                    group.position(pos) > 0 ? () -> stepSelection(-1) : null);
            k.icon(steps.right(28), Icon.CHEVRON_RIGHT, zhEn("下一台 · →", "Next · →"),
                    group.position(pos) + 1 < group.count() ? () -> stepSelection(1) : null);
            k.paint(steps.inset(28,0), (w,h,o) -> center((group.position(pos)+1) + "/" + group.count(),0,0,w,h,11,k.colors.muted));
            left = left.before(112);
        }
        deviceIcon(k, row, left.left(40), 32);
        left = left.after(42);
        String name = row.name() + (row.tier().isEmpty() || row.name().contains(row.tier()) ? "" : " · " + row.tier());
        String hint = deviceState(row);
        k.paint(left, (w,h,over) -> {
            strong(name, 0, 2, w, 22, 13, k.colors.ink);
            text(hint, 0, 22, w, 20, 11, DeviceGrid.color(row.state(), k.colors));
            if (over) ui.deferTooltip(name, hint + (many ? " · " + group.status() : ""), mx, my);
        });
        k.paint(area.bottom(1), (w,h,over) -> rect(0,0,w,h,0,k.colors.trmHairline()));
    }

    private static void deviceIcon(CommanderWidgets k, Device row, CommanderBounds area, int size) {
        var stack = row.identified() ? DeviceIcons.icon(row.station()) : null;
        k.paint(area, (w,h,over) -> { if (over) k.ui.hoverItem(null, stack); });
        if (stack != null) k.root.child(display(null, stack, size).pos(area.cx() - size / 2, area.cy() - size / 2));
        else k.paint(area, (w,h,over) -> com.gtnhrts.ui.glass.RtsIcons.draw(DeviceGrid.placeholderIcon(row),
                w / 2d, h / 2d, size - 4, k.colors.muted));
    }

    boolean stepSelection(int delta) {
        if (batch != null || tab == Tab.AREAS || showingStatus() || view == View.BASES || view == View.LEGACY || view == View.BLOCKED_AREAS || editor.active() || portEditor
                || ui.hasFocusedInput() || browser().drawer.selected() == null) return false;
        var result = browser().result();
        var next = result == null ? null : result.neighbor(browser().drawer.selected(), delta);
        if (next == null) return false;
        if (detailOpen()) showDevice(next.station());
        else previewDevice(next);
        return true;
    }

    private void previewDevice(Device device) {
        browser().drawer.select(device.station().pos);
        ui.setScrollOffset("workspace_info", 0);
        clearStock();
    }

    private void stepDevice(CommanderWidgets k, CommanderBounds bar) {
        var result = browser().result();
        var selectedDevice = browser().drawer.selected();
        var group = result.containing(selectedDevice);
        int total = group == null ? 1 : group.count();
        int current = group == null ? 1 : group.position(selectedDevice) + 1;
        String caption = current + "/" + total;
        int close = bar.w() >= 320 ? 92 : 52;
        k.button(bar.left(close), narrow ? zhEn("← 返回", "← Back") : zhEn("收起", "Hide"),
                Style.TEXT, this::hideDetail);
        if (result.overview(selectedDevice) != null) {
            var selected = group.member(selectedDevice);
            k.button(bar.after(close + 4).right(134), zhEn("单台设置", "Individual setup"), Icon.CHEVRON_RIGHT,
                    Style.OUTLINE, zhEn("再次点击机型也可查看单台", "Or click the selected model again"),
                    inThisWorld(() -> openMember(group, selected)));
            return;
        }
        var controls = bar.after(close + 4).right(218);
        int button = Math.min(72, (controls.w() - 60) / 2);
        k.paint(controls.inset(button, 0), (w, h, hover) -> center(caption, 0, 0, w, h, 11, k.colors.muted));
        stepButton(k, controls.left(button), -1, zhEn("▲ 上一台", "▲ Prev"));
        stepButton(k, controls.right(button), 1, zhEn("▼ 下一台", "▼ Next"));
    }

    private void stepButton(CommanderWidgets k, CommanderBounds area, int delta, String text) {
        var from = browser().drawer.selected();
        var next = browser().result().neighbor(from, delta);
        k.button(area, area.w() < 56 ? text.substring(0, 1) : text, null, Style.TEXT, text,
                next == null ? null : inThisWorld(() -> {
                    var result = browser().result();
                    if (from.equals(browser().drawer.selected()) && result != null && next.equals(result.neighbor(from, delta)))
                        showDevice(next.station());
                }));
    }

    private static void empty(CommanderWidgets k, CommanderBounds b, String hint) {
        k.paint(b, (w,h,hover) -> {
            center(hint, 3, 0, w - 6, h, 12, k.colors.muted);
            if (hover) k.tooltip(hint);
        });
    }

    private boolean claimsReady() {
        String reason = ServerUtilitiesClaims.blockedReason();
        if (reason.isEmpty()) return true;
        toast.accept(reason);
        return false;
    }

    private void rescan() {
        if (!scanning && ServerUtilitiesClaims.blockedReason().isEmpty())
            ClientWarmupManager.get().requestStationScan(Minecraft.getMinecraft());
        refreshAt = 0;
    }

    private void show(View next) {
        if (next == View.LEGACY) listsFromBases = view == View.BASES;
        if (view == View.DEVICES || view == View.REMOVED) previousView = view;
        view = next;
        if (renaming != null) cancelRename();
        resetBrowsing();
        lastFilter = null;
        ui.setScrollOffset("workspace_list", 0);
        if (next == View.DEVICES || next == View.REMOVED) restoreSearch();
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
    }

    private void beginPick(UnifiedBindDraft draft) { startUnifiedBinding.accept(draft); }

    private void newLineMenu() {
        popup(zhEn("新建产线", "New line"), List.of(
                action(zhEn("熔炉或 GT 机器", "Furnace or GT machine"), Icon.MACHINE, editor::selectMachine),
                new LiquidWidgets.MenuOption(zhEn("其他设备 · 自定义样板", "Other devices · Custom pattern"),
                        zhEn("选好进出料的容器，再填入原料和产物", "Choose input and output containers, then enter the recipe"),
                        Icon.PATTERN, false, false, false, inThisWorld(editor::startCustom)),
                action(zhEn("持续生产 · 选择出料口", "Continuous production · Output"),
                        Icon.LINE_CONTINUOUS, () -> editor.startAtOutput(null)),
                action(zhEn("框选生产区域", "Select production area"), Icon.LINE_AREA, editor::startArea),
                action(zhEn("单独保护缓冲箱", "Protect buffer chests"), Icon.LOCK, editor::startBuffers),
                LiquidWidgets.MenuOption.action(zhEn("维护 ›", "Maintenance ›"),
                        Icon.WRENCH, true, inThisWorld(this::maintenanceMenu))));
    }

    private void maintenanceMenu() {
        popup(zhEn("已有产线维护 / 仓室修正", "Maintain existing lines / ports"), List.of(
                action(zhEn("修正多台控制器的仓室", "Adjust linked controllers"), Icon.MULTIBLOCK, () -> beginPick(UnifiedBindDraft.multiblock())),
                action(zhEn("重新识别控制器或指定仓室", "Recheck controller or assign ports"), Icon.WRENCH, () -> openPorts(null))));
    }

    void checkStock(int x, int y) {
        var previous = TaskManager.get().lastStockCheck();
        if (previous != null && !previous.entries().isEmpty()) {
            // 也可从库存页直接打开，工作区可能还没绘制过。
            refresh();
            var options = new ArrayList<LiquidWidgets.MenuOption>();
            options.add(action(zhEn("重新检查全部库存", "Check stock again"), Icon.REFRESH, this::confirmStockCheck));
            var entries = previous.entries();
            for (var group : List.of(StockCheckReport.Result.UNKNOWN, StockCheckReport.Result.KEPT,
                    StockCheckReport.Result.PARTIAL, StockCheckReport.Result.UPDATED, StockCheckReport.Result.SYNCED)) {
                var rows = entries.stream().filter(entry -> entry.result() == group).toList();
                if (!rows.isEmpty()) options.add(action(group.label() + " · " + rows.size(),
                        () -> stockDetails(previous, group, rows, 0)));
            }
            popup(zhEn("上次库存检查 · 点击查看详情", "Last stock check · View details"), options);
            return;
        }
        confirmStockCheck();
    }

    private void stockDetails(StockCheckReport report, StockCheckReport.Result group,
                              List<StockCheckReport.Entry> entries, int start) {
        if (!report.current(Minecraft.getMinecraft())) return;
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        int end = Math.min(start + 6, entries.size());
        for (var row : entries.subList(start, end)) {
            boolean virtual = WorldStation.isZeroWalkVirtualStorage(row.pos());
            String label = row.name() + (virtual ? "" : " " + row.pos());
            String detail = switch (group) {
                case KEPT, UNKNOWN -> stockCheckReason(row);
                case PARTIAL -> zhEn("只更新了读到的物品", "Only reported items updated");
                default -> switch (row.source()) {
                    case "WINDOW" -> zhEn("容器窗口", "Container window");
                    case "LOCAL" -> zhEn("本地世界", "Local world");
                    case "SYNCED" -> zhEn("自动同步", "Auto sync");
                    case "HOLO" -> "HoloInventory";
                    default -> row.source();
                };
            };
            options.add(new LiquidWidgets.MenuOption(label, detail, virtual ? null : Icon.TARGET, false,
                    false, false, virtual ? null : inThisWorld(() -> {
                        if (report.current(Minecraft.getMinecraft())) LineDiagram.locate(row.name(), row.pos());
                    })));
        }
        if (start > 0) options.add(action(zhEn("上一页", "Previous"),
                () -> stockDetails(report, group, entries, start - 6)));
        if (end < entries.size()) options.add(action(zhEn("下一页", "Next"),
                () -> stockDetails(report, group, entries, end)));
        options.add(action(zhEn("返回检查结果", "Back to results"), () -> checkStock(mx, my)));
        popup(group.label() + " · " + (start + 1) + "–" + end + "/" + entries.size(), options);
    }

    private static String stockCheckReason(StockCheckReport.Entry row) {
        String reason = switch (String.valueOf(row.reason())) {
            case "unloaded-or-replaced", "chunk-unloaded", "tile-unavailable" ->
                    zhEn("容器未加载或已更换", "Unloaded or replaced");
            case "player-skip", "excluded" -> zhEn("手动跳过", "Skipped manually");
            case "range-access-or-changed", "not-inspectable" -> zhEn("范围、权限或方块已变化", "Access or block changed");
            case "visit-timeout", "MTEGUI/open timeout", "WAILA/timeout" -> zhEn("等待回复超时", "Timed out");
            case "WAILA/no-usable-fields", "MTEGUI/opened" -> zhEn("回复里没有可用数量", "No usable count");
            case "MTEGUI/unavailable" -> zhEn("远程窗口不可用", "Remote window unavailable");
            default -> zhEn("没读到新数量", "No new count");
        };
        return reason + (row.result() == StockCheckReport.Result.KEPT
                ? zhEn(" · 沿用记录", " · Last stock kept") : zhEn(" · 数量未知", " · Unknown stock"));
    }

    private void confirmStockCheck() {
        var mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return;
        if (!claimsReady()) return;
        if (TaskManager.get().terminalBusy()) {
            toast.accept(zhEn("请等当前任务结束再检查库存", "Finish the current task before checking stock"));
            return;
        }
        var world = mc.theWorld;
        var feet = com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        // The actual inspection repeats discovery at start. This count is a preview, never a list of authorized targets.
        var inspection = StationRegistry.get().planStorageInspection(world, feet);
        int known = inspection.targets().size();
        String summary = known > 0 ? zhEn("待检查 " + known + " · 已同步 " + inspection.current().size(),
                "To check " + known + " · Synced " + inspection.current().size())
                : inspection.hasSyncedStorage() ? zhEn("已有库存同步，重新检查工作区", "Stock synced · Recheck work area")
                : zhEn("检查工作范围内的容器", "Check containers in range");
        String key = com.gtnhrts.client.RtsKeyHandler.stopAllKeyLabel();
        if (!(mc.currentScreen instanceof LiquidCommanderScreen screen)) return;
        screen.confirm(new ActionConfirmation(summary,
                zhEn("原地检查，没读到就保留上次记录 · 按 " + key + " 停止",
                        "Stay in place and keep previous counts on no reply · " + key + " to stop"),
                zhEn("检查全部库存", "Check all stock"), false, () -> {
            if (world != mc.theWorld || mc.thePlayer == null || !claimsReady()) return;
            if (TaskManager.get().terminalBusy()) {
                toast.accept(zhEn("请等当前任务结束再检查库存", "Finish the current task before checking stock"));
                return;
            }
            nextStock = 0;
            toast.accept(RtsUiApi.crafting().startStorageIndex(true).message);
        }));
    }

    private void pickDevices(RegionAction operation, boolean area) {
        // UnifiedBindDraft checks the world and dimension before calling us. Sample current runs at confirmation.
        beginPick(operation.pickDevices(area, positions -> DeviceAccess.changePicked(rules, operation, area, positions,
                StationRegistry.get()::discoveredAt, operation.removing() ? occupiedDevices(!operation.machines()) : Set.of())));
    }

    private void confirmAllow(List<Device> selected) {
        String count = " × " + selected.size();
        boolean boxes = tab == Tab.STORAGE;
        confirm((boxes ? zhEn("指定这些仓储？", "Use these storage locations?")
                        : zhEn("允许使用这些机器？", "Allow these machines?")) + count,
                (boxes ? zhEn("指定仓储", "Use storage") : zhEn("允许使用", "Allow")) + count,
                zhEn("仅限当前选择，保留其他限制", "Selected devices only. Keep other restrictions."), Icon.UNLOCK,
                () -> allowSelected(selected));
    }

    private void allowSelected(List<Device> selected) {
        var registry = StationRegistry.get();
        int allowed = DeviceAccess.allowSelected(rules, selected, RtsUiApi.world().getPlayerFeet(),
                registry::discoveredAt, registry.networkEntrances());
        changed(allowed == 0 ? zhEn("未更改权限，请刷新设备后重试", "No change. Refresh devices and try again.")
                : (tab == Tab.STORAGE ? zhEn("已指定仓储 ", "Selected storage ") : zhEn("已允许使用 ", "Allowed "))
                + allowed + " / " + selected.size()
                + zhEn("，其他限制仍然生效", " · Other restrictions still apply"));
    }

    private void changed(String message) {
        refreshAt = 0;
        if (!message.isEmpty()) toast.accept(message);
    }

    private void popup(String title, List<LiquidWidgets.MenuOption> options) {
        ui.openPointerMenu("work_actions", title, options);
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
        return action(label, null, task);
    }

    private LiquidWidgets.MenuOption action(String label, Icon icon, Runnable task) {
        return LiquidWidgets.MenuOption.action(label, icon, false, inThisWorld(task));
    }

    private void confirm(String title, String operation, String consequence, Icon icon, Runnable task) {
        popup(title, List.of(action(zhEn("取消", "Cancel"), () -> {}),
                new LiquidWidgets.MenuOption(operation, consequence, icon,
                        false, true, icon == Icon.TRASH, inThisWorld(task))));
    }

    private static String[] scopes() {
        return new String[]{zhEn("机器", "Machines"), zhEn("仓储", "Storage"), zhEn("全部", "Both")};
    }

    private void limits(CommanderWidgets k) {
        boolean legacy = view == View.LEGACY;
        var bar = k.body.top(32);
        var list = k.body.below(41);
        k.icon(bar.left(32), Icon.CHEVRON_LEFT, zhEn("返回", "Back"), this::back);
        if (renaming != null) {
            k.content(bar.after(39).before(80), (x,y,w,h,mx,my) -> ui.drawTextInputWithIcon(rename, x,y,w,h,Icon.EDIT));
            k.icon(bar.before(36).right(32), Icon.CHECK, zhEn("保存名称", "Save name"), this::saveRename);
            k.icon(bar.right(32), Icon.CLOSE, zhEn("取消", "Cancel"), this::cancelRename);
            k.title(list.top(40), markLabel(renaming) + "  " + renaming.coordinates());
            return;
        }
        if (view == View.BLOCKED_AREAS) {
            k.title(bar.after(40), zhEn("拉黑区域 ", "Blocked areas ") + blockedAreas.size());
            if (blockedAreas.isEmpty()) empty(k, list, zhEn("没有拉黑区域", "No blocked areas"));
            else k.list("wa_rows", list, blockedAreas.size(),
                    i -> blockedRow(k, blockedAreas.get(i), blockedCounts.get(i), list.w() - 9));
            return;
        }
        var machines = DeviceAccess.restriction(rules, false);
        var boxes = DeviceAccess.restriction(rules, true);
        boolean limited = machines != DeviceAccess.NONE || boxes != DeviceAccess.NONE;
        if (legacy) {
            k.title(bar.after(40).before(limited ? 120 : 0), tab == Tab.STORAGE
                    ? zhEn("指定仓储与限制", "Selected storage and limits") : zhEn("设备限制", "Device restrictions"));
            if (limited) k.button(bar.right(117), zhEn("允许的设备", "Allowed devices"), Style.OUTLINE, () -> {
                if (machines == DeviceAccess.NONE || machines == boxes) explain(boxes);
                else if (boxes == DeviceAccess.NONE) explain(machines);
                else popup(zhEn("选择设备类型", "Choose a device type"), List.of(
                        action(machines.reason(), () -> explain(machines)), action(boxes.reason(), () -> explain(boxes))));
            });
            if (marks.isEmpty()) empty(k, list, limited
                    ? zhEn("还没有允许使用的设备，点“允许的设备”查看", "No devices allowed. Open Allowed devices to review.")
                    : zhEn("没有设备限制", "No restrictions"));
            else k.list("wa_rows", list, marks.size(), i -> markRow(k, marks.get(i), list.w() - 9));
            return;
        }
        k.title(bar.after(40).before(120), zhEn("基地限制", "Base limits"));
        if (limited || !marks.isEmpty()) k.button(bar.right(116), zhEn("设备限制", "Device limits"),
                Icon.LOCK, Style.OUTLINE, null, () -> show(View.LEGACY));
        if (areas.isEmpty()) empty(k, list, zhEn("没有基地限制", "No base limits"));
        else k.list("wa_rows", list, areas.size(), i -> areaRow(k, areas.get(i), i, list.w() - 9));
    }

    private IWidget areaRow(CommanderWidgets k, WorkArea area, int index, int width) {
        int height = 48;
        var row = Flow.row().size(width, height);
        int scopeWidth = Math.min(108, width / 4);
        var p = k.colors;
        String name = StorageListRow.areaName(area.region(), index);
        String detail = areaCounts.get(index) + "    " + StorageListRow.bounds(area.region());
        row.child(k.action(width - 97 - scopeWidth, height, (w,h,over) -> {
            strong(name, 5,2,w - 10,22,13,area.enabled() ? p.ink : p.muted);
            text(detail,5,24,w - 10,21,11,p.muted);
            if (over) ui.deferTooltip(name, detail, mx, my);
        }, null));
        row.child(k.action(scopeWidth, height, (w,h,over) -> {
            rect(2,7,w - 4,h - 14,4,over ? p.hover : p.surface);
            center(scopes()[area.scope().ordinal()] + " ▾",0,0,w,h,12,p.ink);
            if (over) k.tooltip(zhEn("选择这个范围内可以使用的设备", "Choose what is allowed in this area"));
        }, button -> {
            if (button != 0) return;
            var options = new ArrayList<LiquidWidgets.MenuOption>();
            var names = scopes();
            for (var scope : AreaScope.values()) options.add(LiquidWidgets.MenuOption.item(names[scope.ordinal()],
                    scope == area.scope(), inThisWorld(() -> editArea(area, scope, area.enabled()))));
            popup(name, options);
        }));
        row.child(k.action(63,height,(w,h,over) -> {
            center(area.enabled() ? zhEn("已启用", "On") : zhEn("已停用", "Off"),0,0,w,h,12,area.enabled() ? p.accent : p.muted);
            if (over) k.tooltip(area.enabled() ? zhEn("停用范围", "Disable area") : zhEn("启用范围", "Enable area"));
        }, button -> { if (button == 0) inThisWorld(() -> editArea(area, area.scope(), !area.enabled())).run(); }));
        row.child(icon(k, Icon.TRASH, zhEn("删除范围", "Delete area"),
                () -> confirm(name, zhEn("删除范围", "Delete work area"),
                        zhEn("取消这个范围的限制，方块会保留", "Remove the area limit. Keep the blocks."), Icon.TRASH, () -> {
                            if (rules.removeWorkArea(area)) changed(zhEn("范围已删除", "Area removed"));
                            else changed(zhEn("范围已变化，请重新选择", "Area changed. Select it again."));
                        })));
        return row;
    }

    private void toggleArea(RemovedArea area, boolean enabled, boolean fetch, boolean deposit) {
        boolean denyMachines = enabled && !area.storage() && !area.enabled();
        boolean denyStorage = enabled && (!fetch && (!area.enabled() || area.allowFetch())
                || !deposit && (!area.enabled() || area.allowDeposit()));
        if (denyMachines && occupiedDevices(false).stream().anyMatch(area.region()::contains)
                || denyStorage && occupiedDevices(true).stream().anyMatch(area.region()::contains)) {
            toast.accept(zhEn("区域内有设备正在使用，请稍后重试", "Devices in this area are in use. Try again later."));
            return;
        }
        if (rules.updateRemovedArea(area, enabled, fetch, deposit)) rescan();
        else changed(zhEn("区域未更新，请刷新后重试", "Area unchanged. Refresh and try again."));
    }

    private IWidget permission(CommanderWidgets k, RemovedArea area, boolean fetch, int width) {
        boolean checked = fetch ? area.allowFetch() : area.allowDeposit();
        return k.action(width, 36, (w,h,over) -> {
            var p = k.colors;
            CommanderSkin.inputBox(p, 5, 10, 16, 16, over, false);
            if (checked) com.gtnhrts.ui.glass.RtsIcons.draw(Icon.CHECK, 13, 18, 13, area.enabled() ? p.accent : p.muted);
            strong(fetch ? zhEn("可取", "Take") : zhEn("可存", "Store"), 25, 0, w - 26, h, 12,
                    area.enabled() ? p.ink : p.muted);
            if (over) k.tooltip((fetch ? zhEn("允许从区内仓储取料", "Allow taking from storage in this area")
                    : zhEn("允许向区内仓储存货", "Allow depositing into storage in this area"))
                    + (area.enabled() ? zhEn("，其他限制仍有效", " · Other rules still apply")
                    : zhEn("，恢复后生效", " · Applies on resume")));
        }, b -> {
            if (b == 0) inThisWorld(() -> toggleArea(area, area.enabled(), fetch ? !checked : area.allowFetch(),
                    fetch ? area.allowDeposit() : !checked)).run();
        });
    }

    private IWidget icon(CommanderWidgets k, Icon symbol, String label, Runnable event) {
        return k.action(34,48,(w,h,over) -> {
            int color = over ? symbol == Icon.TRASH ? k.colors.trmDanger() : k.colors.accent : k.colors.muted;
            com.gtnhrts.ui.glass.RtsIcons.draw(symbol,w / 2d,h / 2d,16,color);
            if (over) k.tooltip(label);
        }, button -> { if (button == 0) event.run(); });
    }

    private void cancelRename() {
        renaming = null;
        editingArea = null;
        ui.setFocusedInputId(null);
    }

    private IWidget markRow(CommanderWidgets k, StorageListRow row, int width) {
        var flow = Flow.row().size(width,48);
        String label = markLabel(row);
        String key = row.kind().name() + row.coordinates();
        boolean editable = row.kind() != Kind.PASSIVE;
        flow.child(k.action(width - (editable ? 102 : 68),48,(w,h,over) -> {
            boolean located = ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key);
            strong(label,5,2,w - 10,22,13,located ? k.colors.accent : k.colors.ink);
            text(row.coordinates(),5,24,w - 10,20,11,k.colors.muted);
            if (over) ui.deferTooltip(label, row.coordinates(), mx, my);
        },null));
        flow.child(icon(k, Icon.TARGET, zhEn("定位或取消高亮", "Locate or clear highlight"), inThisWorld(() -> {
            Minecraft mc = Minecraft.getMinecraft();
            if (ProjectionRenderer.isLocated(mc, key)) {
                ProjectionRenderer.clearLocatedMark();
                return;
            }
            ProjectionRenderer.locate(mc, key, row.highlightBounds(), row.kind() == Kind.WHITELIST || row.kind() == Kind.MACHINE_ALLOW);
            Builder3DHud.GlobalToastBus.post(label + "  " + row.coordinates());
            if (mc.currentScreen instanceof LiquidCommanderScreen screen) screen.requestAnimatedClose();
        })));
        if (editable) flow.child(icon(k, Icon.EDIT, zhEn("重命名", "Rename"), inThisWorld(() -> {
            renaming = row;
            rename.value = row.customName(rules);
            ui.setFocusedInputId(rename.id);
            rename.caretPos = rename.value.length();
            rename.allSelected = true;
        })));
        flow.child(icon(k, Icon.TRASH, zhEn("移除规则", "Remove rule"), inThisWorld(() -> {
            int expected = rules.getRevision();
            String warning = row.kind() == Kind.WHITELIST && rules.onlyListedStorage()
                    ? zhEn("取消指定后，其他仓储不会自动获得权限", "Other storage stays restricted.")
                    : zhEn("移除这条规则，方块会保留", "Keep the blocks in place");
            confirm(label + " " + row.coordinates(), zhEn("移除规则", "Remove rule"), warning, Icon.TRASH, () -> {
                if (rules.getRevision() != expected) {
                    changed(zhEn("规则已变化，请重新确认", "Rules changed. Review them again."));
                    return;
                }
                if (ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key)) ProjectionRenderer.clearLocatedMark();
                changed(row.remove(storage).message);
            });
        })));
        return flow;
    }

    private void editArea(WorkArea area, AreaScope next, boolean enabled) {
        boolean updated = rules.updateWorkArea(area, next, enabled);
        changed(updated ? zhEn("工作区已更新", "Area updated")
                : zhEn("区域重复或已变化，请重新选择", "Area already exists or has changed"));
    }

    void areaSaved() {
        if (search != null && tab == Tab.AREAS) search.value = "";
        ui.setScrollOffset("wa_rows", 0);
        refreshAt = 0;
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
        boolean ok = worldId != null && worldId.equals(rules.worldId()) && (editingArea == null
                ? renaming.rename(rules, rename.value) : rules.renameRemovedArea(editingArea, rename.value));
        cancelRename();
        changed(ok ? zhEn("名称已保存", "Name saved") : zhEn("列表有变化，请重新选择", "List changed. Select the entry again."));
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
        } else if (controller == null || detailOpen() || controller.equals(drawer().selected())) {
            portEditor = false;
            controller = null;
        } else openPorts(null);
    }

    private void openPorts(BlockPos3 pos) {
        ui.setFocusedInputId(null);
        ui.setScrollOffset("wa_rows", 0);
        portEditor = true;
        controller = pos;
        portRows.clear();
        selectedPorts.clear();
        overrides.clear();
        var world = Minecraft.getMinecraft().theWorld;
        if (pos == null) {
            BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
            controllers = GtMachineInspector.controllers(world, feet);
            for (var saved : rules.bindings().keySet()) controllers.putIfAbsent(saved, zhEn("未加载", "Unavailable"));
            portRows.addAll(controllers.keySet());
            if (feet != null) portRows.sort(java.util.Comparator.comparingDouble(p -> p.distSq(feet)));
            return;
        }
        var feet = RtsUiApi.world().getPlayerFeet();
        var fresh = StationRegistry.get().reinspectMachine(world, pos, feet);
        if (fresh != null && fresh.blast != null) {
            String reason = StationDiagnostics.restriction(fresh, rules, feet);
            changed(reason.isEmpty() ? fresh.blast.description() : reason);
        }
        choices = GtMachineInspector.portChoices(world, pos);
        openedBinding = rules.binding(pos);
        MultiblockBinding saved = editor.binding(pos);
        if (saved != null) {
            selectedPorts.putAll(saved.ports());
            overrides.addAll(saved.overrides());
        }
        if (fresh != null && choices != null) {
            for (var group : List.of(fresh.inputBuses, fresh.outputBuses, fresh.inputHatches, fresh.outputHatches))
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
                changed(zhEn("已自动识别仓室，无需保存", "Ports already detected"));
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
            changed(clear ? zhEn("已恢复自动识别", "Automatic detection restored") : zhEn("已更新仓室", "Ports updated"));
        }
        leavePorts();
    }

    private void ports(CommanderWidgets k) {
        var bar = k.body.top(32);
        boolean picking = controller == null;
        k.icon(bar.left(32), Icon.CHEVRON_LEFT, zhEn("返回", "Back"), this::leavePorts);
        String title = picking ? zhEn("多方块仓室", "Multiblock ports")
                : (choices == null ? zhEn("未加载", "Unavailable") : choices.name())
                + zhEn(" · 已选 ", " · Selected ") + selectedPorts.size();
        var saved = picking ? null : editor.binding(controller);
        int saveWidth = bar.w() < 410 ? 32 : 104;
        var caption = bar.after(40).before(picking ? 0 : saveWidth + (saved == null ? 6 : 42));
        k.paint(caption, (w,h,over) -> {
            strong(title,0,0,w,h,14,k.colors.ink);
            if (over) k.tooltip(title);
        });
        if (!picking) {
            if (saved != null) k.icon(bar.before(saveWidth + 5).right(32), Icon.REFRESH,
                    zhEn("恢复自动识别", "Restore auto"), () -> confirm(
                            zhEn("要清除手动指定的仓室吗？", "Clear the manual port selection?"),
                            zhEn("恢复自动识别", "Detect ports automatically"), "", Icon.REFRESH, () -> savePorts(true)));
            String save = editor.active() ? zhEn("加入草稿", "Use in draft") : zhEn("保存仓室", "Save ports");
            k.button(bar.right(saveWidth), saveWidth == 32 ? "" : save, editor.active() ? Icon.CHECK : Icon.SAVE,
                    Style.PRIMARY, save, inThisWorld(() -> savePorts(false)));
        }
        var list = k.body.below(40);
        if (portRows.isEmpty()) {
            empty(k, list, picking ? zhEn("附近没有多方块控制器", "No loaded controllers")
                    : zhEn("没有可用的仓室，请检查结构和保护范围", "Check structure and protection rules"));
            return;
        }
        var positions = List.copyOf(portRows);
        k.list("wa_rows", list, positions.size(), index -> portRow(k, positions.get(index), list.w() - 9, picking));
    }

    private IWidget portRow(CommanderWidgets k, BlockPos3 pos, int width, boolean picking) {
        String label;
        boolean checked;
        Runnable click;
        if (picking) {
            label = controllers.get(pos);
            checked = rules.binding(pos) != null;
            if (checked) label += zhEn(" · 手动指定", " · Manual");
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
            label += overrides.contains(port.kind()) ? zhEn(" · 手动指定", " · Manual") : zhEn(" · 自动识别", " · Automatic");
            boolean missing = choices == null || !choices.ports().containsKey(pos);
            if (missing || checked && !port.equals(selectedPorts.get(pos))) label += zhEn(" · 已失效", " · Invalid");
            int others = rules.otherBindingCount(controller, pos);
            if (!missing && others > 0) label += checked
                    ? zhEn(" · " + (others + 1) + " 台机器共用", " · Shared by " + (others + 1))
                    : zhEn(" · 已有 " + others + " 台机器使用，可共用", " · Shared by " + others);
            click = inThisWorld(() -> {
                overrides.add(port.kind());
                if (checked) selectedPorts.remove(pos);
                else selectedPorts.put(pos, port);
                if (missing) portRows.remove(pos);
            });
        }
        String name = label;
        var p = k.colors;
        return k.action(width,46,(w,h,over) -> {
            if (over || checked && !picking) rect(0,1,w,h - 2,4,over ? p.hover : p.trmAccentSoft());
            rect(0,h - 1,w,1,0,p.trmHairline());
            strong(name,7,1,w - 46,23,13,p.ink);
            text(pos.toString(),7,23,w - 46,20,12,p.muted);
            com.gtnhrts.ui.glass.RtsIcons.draw(picking ? Icon.CHEVRON_RIGHT : checked ? Icon.CHECK : Icon.PLUS,
                    w - 18,h / 2d,17,checked ? p.accent : p.muted);
            if (over) ui.deferTooltip(name, pos.toString(), mx, my);
        }, button -> { if (button < 2) click.run(); });
    }

    private void deviceFooter(CommanderWidgets k, CommanderBounds bar, boolean boxes, boolean removed) {
        var result = browser().result();
        if (showingRecords) {
            if (result.count() > 0) k.paint(bar, (w,h,over) -> text(
                    zhEn("上次记录 · 只读", "Last seen · Read only") + " ×" + result.count(), 2, 0, w - 4, h, 12, k.colors.muted));
            return;
        }
        var regions = blockedAreas;
        var mode = DeviceAccess.restriction(rules, boxes);
        boolean showRemoved = removed || result.removedCount() > 0 || !regions.isEmpty();
        int end = !showRemoved ? 0 : bar.w() < 350 ? 88 : 118;
        String button = removed ? zhEn("返回设备", "Back") : zhEn("黑名单 ", "Blacklist ") + result.removedCount()
                + (regions.isEmpty() ? "" : zhEn(" · 含区域", " + areas"));
        if (showRemoved) k.button(bar.right(end), button, null, Style.TEXT, null, () -> show(removed ? View.DEVICES : View.REMOVED));
        var rest = bar.before(end + 3);
        if (removed && !regions.isEmpty()) {
            k.button(rest.right(126), zhEn("拉黑区域 ", "Blocked areas ") + regions.size(), Style.OUTLINE,
                    () -> show(View.BLOCKED_AREAS));
            rest = rest.before(130);
        } else if (!removed) {
            if (mode != DeviceAccess.NONE || !marks.isEmpty() || !areas.isEmpty()) {
                int width = rest.w() < 220 ? 32 : 80;
                k.button(rest.right(width), width == 32 ? "" : zhEn("限制", "Limits"), Icon.LOCK, Style.OUTLINE,
                        mode == DeviceAccess.NONE ? zhEn("查看旧设备限制", "Review saved restrictions") : mode.reason(),
                        () -> show(areas.isEmpty() ? View.LEGACY : View.BASES));
                rest = rest.before(width + 4);
            }
            if (mode != DeviceAccess.NONE) {
                var pending = result.tiles().stream().flatMap(group -> group.members().stream())
                        .filter(DeviceAccess::candidate).toList();
                if (!pending.isEmpty()) {
                    int width = rest.w() < 190 ? 32 : 118;
                    String countLabel = " × " + pending.size();
                    String label = (boxes ? zhEn("指定筛选出的仓储", "Use filtered storage")
                            : zhEn("允许使用筛选结果", "Allow filtered machines")) + countLabel;
                    String action = boxes ? zhEn("指定仓储", "Select storage") : zhEn("允许使用", "Allow");
                    k.button(rest.right(width), width == 32 ? "" : action + countLabel,
                            Icon.UNLOCK, Style.OUTLINE, label, () -> confirmAllow(pending));
                    rest = rest.before(width + 4);
                }
            }
        }
        if (result.count() == 0) return;
        String count = result.count() + (boxes ? zhEn(" 个仓储入口", result.count() == 1 ? " storage port" : " storage ports")
                : zhEn(" 台机器", result.count() == 1 ? " machine" : " machines"));
        String caption = result.opened() == null ? count : result.opened().title();
        k.paint(rest, (w,h,over) -> {
            text(caption, 2, 0, w - 4, h, 12, k.colors.muted);
            if (over) k.tooltip(caption);
        });
    }

    private void describe(Group group) {
        var d = group.first();
        String title = group.title();
        if (showingRecords) {
            ui.deferTooltip(title, zhEn("上次记录 · ", "Last seen · ") + ServerUtilitiesClaims.workspaceStatus(), mx, my);
            return;
        }
        if (!d.tier().isEmpty() && !title.contains("(" + d.tier() + ")")) title += " · " + d.tier();
        String sub;
        if (batch != null) {
            int selected = batch.selectedCount(group);
            sub = selected == group.count() ? zhEn("点击取消选择", "Click to deselect")
                    : group.single() ? zhEn("点击选择", "Click to select") : zhEn("点击选择整组", "Select this group");
            if (!group.single()) sub = zhEn("已选 ", "Selected ") + selected + "/" + group.count() + " · " + sub;
        } else {
            sub = group.single() || d.removed() ? deviceState(d)
                    : d.storage() ? group.members().stream().filter(m -> m.state() == State.READY).count()
                            + zhEn(" 个入口可用", " usable entrances") : group.status();
            if (!group.single()) sub += zhEn(" · 再次点击查看单台", " · Click again for individual devices");
            if (group.members().stream().anyMatch(DeviceAccess::candidate))
                sub += d.storage() ? zhEn(" · Shift + 左键指定本组", " · Shift-click to select storage")
                        : zhEn(" · Shift + 左键允许使用本组", " · Shift-click to allow group");
        }
        if (group.single() && d.fluid() != null) sub = d.fluid().description() + " · " + sub;
        if (d.storage() && (batch != null || !group.single())) {
            int paused = group.pausedCount();
            if (paused > 0) sub += zhEn(" · 暂停存取", " · Transfers paused")
                    + (group.single() ? "" : " " + paused + "/" + group.count());
        }
        ui.deferTooltip(title, sub, mx, my);
    }

    private void select(Group group, int mouse) {
        if (showingRecords || mouse > 1) return;
        inThisWorld(() -> {
            if (batch != null) {
                if (mouse == 0) batch.toggle(group);
                return;
            }
            if (mouse == 1) {
                browser().clearGesture();
                if (group.single()) stationMenu(group.first());
                else groupMenu(group);
                return;
            }
            if (net.minecraft.client.gui.GuiScreen.isShiftKeyDown()) {
                var selected = group.members().stream().filter(DeviceAccess::candidate).toList();
                if (!selected.isEmpty()) {
                    confirmAllow(selected);
                    return;
                }
            }
            browser().selectTile(group);
            resetDeviceDetails();
        }).run();
    }

    private void openMember(Group group, Device member) {
        browser().open(group);
        showDevice(member.station());
    }

    private static String allowGroupLabel(Group group) {
        return group.first().storage() ? zhEn("指定本组", "Use group") : zhEn("允许使用本组", "Allow group");
    }

    private void groupMenu(Group group) {
        var items = new ArrayList<LiquidWidgets.MenuOption>();
        items.add(action(zhEn("查看单台", "View individual devices"), Icon.CHEVRON_RIGHT, () -> {
            var selected = group.member(browser().drawer.selected());
            openMember(group, selected == null ? group.first() : selected);
        }));
        var pending = group.members().stream().filter(DeviceAccess::candidate).toList();
        if (!pending.isEmpty()) items.add(action(allowGroupLabel(group) + " × " + pending.size(),
                Icon.UNLOCK, () -> confirmAllow(pending)));
        if (!group.first().removed() && group.first().storage())
            items.add(action(zhEn("本组用途与优先级", "Group use and priority") + " × " + group.count(),
                    Icon.SETTINGS, () -> openStorageOptions(group.members())));
        if (!group.first().removed() && group.first().station().type == StationType.GT_MULTIBLOCK) {
            var world = Minecraft.getMinecraft().theWorld;
            var controllers = group.members().stream().filter(row -> row.station().type == StationType.GT_MULTIBLOCK
                    && GtMachineInspector.portChoices(world, row.station().pos) != null).toList();
            if (controllers.size() > 1) items.add(action(zhEn("调整多台机器的仓室", "Adjust unit ports")
                    + " × " + controllers.size(), Icon.MULTIBLOCK, () -> {
                var draft = UnifiedBindDraft.multiblock();
                for (var row : controllers) {
                    var result = draft.pickMultiblockController(world, row.station().pos);
                    if (!result.ok) { changed(result.message); return; }
                }
                beginPick(draft);
            }));
        }
        boolean remove = !group.first().removed();
        items.add(action((remove ? zhEn("拉黑本组", "Blacklist group") : zhEn("本组解除拉黑", "Unblock group"))
                + " × " + group.count(), remove ? Icon.LOCK : Icon.UNLOCK, () -> confirmDevices(group.members(), remove)));
        popup(group.title(), items);
    }

    private void explain(DeviceAccess mode) {
        int expected = rules.getRevision();
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        options.add(LiquidWidgets.MenuOption.item(mode.reason(), false, null));
        options.add(LiquidWidgets.MenuOption.item(tab == Tab.STORAGE ? zhEn("右键仓储后点“指定此仓储”",
                "Right-click and choose Use this storage") : zhEn("选择设备后点“允许使用”",
                "Select a device and choose Allow this device"), false, null));
        if (view != View.LEGACY) options.add(action(zhEn("查看设备限制", "View restrictions"), () -> show(View.LEGACY)));
        if (mode == DeviceAccess.STORAGE || mode == DeviceAccess.LINKED && tab == Tab.STORAGE) {
            options.add(action(zhEn("仓储设置", "Storage settings"), () -> {
                if (Minecraft.getMinecraft().currentScreen instanceof LiquidCommanderScreen screen) screen.openStorageSettings();
            }));
            popup(zhEn("只用指定仓储", "Only designated storage"), options);
            return;
        }
        options.add(action(zhEn("恢复默认设置…", "Restore defaults…"), () -> {
            var choices = new ArrayList<LiquidWidgets.MenuOption>();
            choices.add(LiquidWidgets.MenuOption.item(mode.change(), false, null));
            choices.add(LiquidWidgets.MenuOption.item(zhEn("保留设备标记、存取限制和产线保护",
                    "Keep marks, the blacklist, transfer rules and reserved ports"), false, null));
            if (mode != DeviceAccess.MACHINES) {
                choices.add(LiquidWidgets.MenuOption.item(zhEn("范围外的仓储将不再可用", "Out-of-range storage will be excluded"), false, null));
                if (!rules.isAllowAe2WirelessInWhitelistMode())
                    choices.add(LiquidWidgets.MenuOption.item(zhEn("已绑定的无线终端也会恢复使用", "Linked wireless terminals will be enabled"), false, null));
            }
            choices.add(action(zhEn("取消", "Cancel"), () -> {}));
            choices.add(action(zhEn("确认恢复默认设置", "Confirm restore"), () -> {
                if (TaskManager.get().terminalBusy() || TaskManager.get().hasWorkspaceOperations()) {
                    toast.accept(zhEn("任务结束后再修改使用范围", "Wait for the current task to finish."));
                    return;
                }
                if (rules.getRevision() != expected || !mode.restoreDefault(rules)) {
                    changed(zhEn("规则已变化，请重新确认", "Rules changed. Review them again."));
                    return;
                }
                changed(zhEn("已恢复默认设置，设备标记已保留", "Defaults restored. Device marks kept."));
                rescan();
            }));
            popup(zhEn("允许使用范围内的其他设备？", "Allow other devices in range?"), choices);
        }));
        popup(zhEn("使用限制", "Access restrictions"), options);
    }

    private void allow(Device row) {
        allowSelected(List.of(row));
    }

    private static boolean canConfigure(WorldStation station) {
        return station != null && (station.type == StationType.GT_SINGLEBLOCK || station.type == StationType.GT_MULTIBLOCK
                || station.type == StationType.VANILLA_FURNACE);
    }

    private void modelDetail(CommanderWidgets k, CommanderBounds area, Group group) {
        var b = area.inset(CommanderBounds.ROW_PAD, 0);
        var first = group.first();
        deviceIcon(k, first, b.top(46).left(34), 34);
        var title = b.top(46).after(42);
        String name = first.station().displayName;
        if (!first.tier().isEmpty() && !name.endsWith("(" + first.tier() + ")")) name += " (" + first.tier() + ")";
        String headline = name + " × " + group.count();
        String state = group.status();
        k.paint(title, (w,h,over) -> {
            strong(headline, 0, 0, w, 24, 13, k.colors.ink);
            text(state, 0, 24, w, 20, 11, k.colors.muted);
            if (over) ui.deferTooltip(headline, state, mx, my);
        });
        var details = new ArrayList<Info>();
        boolean multi = first.station().type == StationType.GT_MULTIBLOCK;
        if (multi) {
            portGroup(details, zhEn("物品输入总线", "Item inputs"), group.ports(st -> st.inputBuses));
            portGroup(details, zhEn("物品输出总线", "Item outputs"), group.ports(st -> st.outputBuses));
            portGroup(details, zhEn("流体输入仓", "Fluid inputs"), group.ports(st -> st.inputHatches));
            portGroup(details, zhEn("流体输出仓", "Fluid outputs"), group.ports(st -> st.outputHatches));
        }
        var bar = b.below(50).top(26);
        k.title(bar, multi ? zhEn("仓室合计", "Total ports") : zhEn("组内机器", "Machines"));
        if (multi) {
            k.paint(bar.after(84), (w,h,over) -> right(zhEn("共用仓室只计一次", "Shared ports counted once"),
                    0,0,w,h,11,k.colors.muted));
            details.add(new Info(zhEn("组内机器", "Machines"), zhEn("点选查看单台", "Select to view"), null));
        }
        int ordinal = 0;
        for (var member : group.members()) {
            details.add(new Info("#" + (++ordinal) + " · " + member.name(), deviceState(member), () -> openMember(group, member)));
        }
        var pending = group.members().stream().filter(DeviceAccess::candidate).toList();
        var list = b.below(80);
        if (!pending.isEmpty()) {
            k.button(list.bottom(26), allowGroupLabel(group) + " × " + pending.size(),
                    Style.PRIMARY, inThisWorld(() -> confirmAllow(pending)));
            list = list.above(30);
        }
        infoRows(k, list, details);
    }

    private void deviceDetail(CommanderWidgets k, CommanderBounds area, Device row, boolean boxes, boolean removed) {
        var device = row.station();
        var pos = device.pos;
        var p = k.colors;
        var proxy = proxyByMachine.get(pos);
        var b = area.inset(CommanderBounds.ROW_PAD, 0);
        int hero = Math.max(42, Math.min(48, b.h() / 6));
        int art = Math.min(36, hero - 10);
        var title = b.top(hero);
        deviceIcon(k, row, title.left(art), art);
        var info = title.after(art + 8).before(66);
        String name = row.name();
        String tier = "(" + row.tier() + ")";
        String headline = row.tier().isEmpty() || name.endsWith(tier) ? name : name + " " + tier;
        String state = deviceState(row);
        int vColor = DeviceGrid.voltageColor(row);
        int barOff = vColor != 0 ? 6 : 0;
        k.paint(info, (w,h,over) -> {
            if (vColor != 0) com.gtnhrts.ui.glass.LiquidGlassRenderer.chamferFill(0, 2, 3, h - 4, 0, 0, vColor);
            strong(headline, barOff, 0, w - barOff, h / 2, 13, p.ink);
            text(state, barOff, h / 2, w - barOff, h / 2, 12, DeviceGrid.color(row.state(), p));
            if (over) ui.deferTooltip(headline, state, mx, my);
        });
        if (!WorldStation.isZeroWalkVirtualStorage(pos) && row.identified())
            k.icon(title.right(66).left(30), Icon.TARGET, zhEn("定位", "Locate"),
                    inThisWorld(() -> LineDiagram.locate(device.displayName, pos)));
        if (!removed) k.icon(title.right(30), Icon.MORE, zhEn("更多操作", "More"),
                inThisWorld(() -> stationMenu(row)));
        var footer = b.bottom(26);
        String removal = removed ? zhEn("解除拉黑", "Unblock") : boxes ? zhEn("拉黑仓储", "Blacklist storage") : zhEn("拉黑机器", "Blacklist machine");
        k.button(removed || boxes && row.reason() != Access.NOT_LISTED ? footer : footer.cell(0,2,4),
                removal, removed ? Style.OUTLINE : Style.DANGER, inThisWorld(() -> changeDevices(List.of(row), !removed)));
        b = b.below(hero + 4).above(30);
        if (removed) {
            empty(k, b, rules.removed(pos, boxes)
                    ? zhEn("解除拉黑后仍遵守原有权限和产线保护", "Saved permissions and protection still apply")
                    : zhEn("解除本次拉黑，保留其他限制", "Unblock this device and keep other restrictions"));
            return;
        }
        var action = footer.cell(1,2,4);
        if (row.reason() == Access.NOT_LISTED) {
            var mode = DeviceAccess.restriction(rules, boxes);
            k.button(action, boxes ? zhEn("指定此仓储", "Use this storage") : zhEn("允许使用", "Allow this device"),
                    Style.PRIMARY, inThisWorld(() -> allow(row)));
            k.paint(b.top(26), (w,h,over) -> {
                center(mode.reason(), 0,0,w,h,12,p.trmWarn());
                if (over) k.tooltip(mode.reason());
            });
            k.button(b.below(27).top(28), zhEn("查看使用限制", "Review restrictions"),
                    Style.OUTLINE, () -> explain(mode));
            return;
        }
        if (boxes) {
            if (!row.fetch() || rules.isManuallyBlocked(pos)) return;
            stockDetails(k, b, pos);
        } else {
            if (canConfigure(device)) k.button(action, proxy == null ? zhEn("设置产线", "Set up line")
                    : zhEn("编辑产线", "Edit line"), Style.PRIMARY, inThisWorld(() -> configure(device)));
            machineDetails(k, b, device, proxy);
        }
    }

    private void configure(WorldStation device) {
        var proxy = proxyByMachine.get(device.pos);
        if (proxy == null) editor.openMachine(device, null);
        else editLine(proxy);
    }

    private void stockDetails(CommanderWidgets k, CommanderBounds b, BlockPos3 pos) {
        var p = k.colors;
        String title = switch (stockStatus) {
            case HISTORICAL -> zhEn("上次库存", "Last stock");
            case PARTIAL -> zhEn("可见库存", "Visible stock");
            default -> zhEn("库存记录", "Stock record");
        };
        k.title(b.top(26).before(116), title);
        k.button(b.top(26).right(112), zhEn("检查此处", "Check here"), Icon.SCAN_STORAGE, Style.OUTLINE,
                zhEn("仅检查当前选中的容器", "Check only this container")
                        + (stockStatus == Status.RESTRICTED ? "" : "\n" + com.gtnhrts.client.ObservationText.storage(pos)
                        + com.gtnhrts.client.ObservationText.tank(pos)), inThisWorld(() -> {
                    if (!claimsReady()) return;
                    nextStock = 0;
                    toast.accept(RtsUiApi.crafting().startStorageIndex(pos).message);
                }));
        var list = b.below(30);
        if (stock.isEmpty()) {
            empty(k, list, switch (stockStatus) {
                case EMPTY -> zhEn("库存为空", "Empty");
                case PARTIAL -> zhEn("没有可见的库存记录", "No visible stock records");
                case RESTRICTED -> zhEn("无法读取此仓储", "Storage unavailable");
                default -> zhEn("暂无库存记录", "No stock record yet");
            });
            return;
        }
        if (list.h() >= 52 && list.w() >= 150 && StorageContents.singleFluid(stock, stockStatus)) {
            StorageContents.tank(k, list, stock.get(0), stockLowerBound);
            return;
        }
        int height = 26;
        var entries = stock;
        boolean minimum = stockLowerBound;
        int art = height - 6;
        k.virtualList("workspace_info", list, entries.size(), height, i -> entries.get(i).getKey(),
                (index, w, h, over) -> {
                    var item = entries.get(index);
                    var key = item.getKey();
                    rect(0, h - 1, w, 1, 0, p.trmHairline());
                    var amount = minimum ? StorageContents.litres(item.getValue(), true)
                            : OrderMaterials.amount(key, item.getValue());
                    int width = minimum ? 116 : 84;
                    text(key.displayName, art + 8, 0, w - art - width - 9, h, 12, p.ink);
                    right(amount, w - width - 2, 0, width, h, 12, p.muted);
                    if (over) k.tooltip(key.displayName + " × " + amount);
                }, null);
    }

    private void machineDetails(CommanderWidgets k, CommanderBounds b, WorldStation station, ProductionLine proxy) {
        boolean multi = station.type == StationType.GT_MULTIBLOCK;
        k.title(b.top(26).before(136), multi ? zhEn("本机仓室", "Unit ports") : zhEn("设备信息", "Details"));
        if (multi) k.button(b.top(26).right(136), rules.binding(station.pos) == null ? zhEn("自动识别 · 调整", "Auto · Adjust")
                : zhEn("已手动调整", "Adjusted"), Style.TEXT, inThisWorld(() -> openPorts(station.pos)));
        var details = new ArrayList<Info>();
        if (multi) {
            if (station.blast != null) furnaceDetails(details, station);
            portGroup(details, zhEn("物品输入总线", "Item inputs"), station.inputBuses);
            portGroup(details, zhEn("物品输出总线", "Item outputs"), station.outputBuses);
            portGroup(details, zhEn("流体输入仓", "Fluid inputs"), station.inputHatches);
            portGroup(details, zhEn("流体输出仓", "Fluid outputs"), station.outputHatches);
            for (var other : stations) if (station.sharesMaterialPortWith(other.station()))
                details.add(new Info(zhEn("共用仓室", "Shared port"), other.station().displayName,
                        () -> locate(other.station())));
        } else {
            details.add(new Info(zhEn("类型", "Type"), LiquidCommanderScreen.formatStationType(station.type), null));
            if (station.tier > 0 && station.tier < RtsTheme.GT_TIER_NAMES.length
                    && !station.isBronzeSteam() && !station.isHighPressureSteam())
                details.add(new Info(zhEn("电压等级", "Voltage"), RtsTheme.GT_TIER_NAMES[station.tier], null));
        }
        if (proxy != null) {
            details.add(new Info(zhEn("所属产线", "Production line"), lineTitle(proxy), () -> openLine(proxy)));
            for (var material : proxy.setup.supplies()) details.add(new Info(material.isFluid() ? zhEn("管道供液", "Piped")
                    : zhEn("保留物品", "Installed"), material.displayName, null));
        }
        infoRows(k, b.below(30), details);
    }

    private void infoRows(CommanderWidgets k, CommanderBounds list, List<Info> details) {
        var p = k.colors;
        k.list("workspace_info", list, details.size(), index -> {
            var info = details.get(index);
            int height = 26;
            var action = info.choose == null ? null : inThisWorld(info.choose);
            return k.action(list.w() - 10, height, (w,h,over) -> {
                rect(0, h - 1, w, 1, 0, p.trmHairline());
                text(info.name, 2, 0, w / 2 - 4, h, 12, p.ink);
                right(info.value + (action != null ? "  ›" : ""), w / 2, 0, w / 2 - 4, h, 12,
                        action != null ? p.accent : p.muted);
                if (over) k.tooltip(info.name + " · " + info.value);
            }, action == null ? null : mouse -> { if (mouse == 0) action.run(); });
        });
    }

    private void furnaceDetails(List<Info> details, WorldStation st) {
        var report = st.blast;
        String restriction = StationDiagnostics.restriction(st, rules, RtsUiApi.world().getPlayerFeet());
        details.add(new Info(zhEn("重新识别", "Recheck"), report.description(), () -> {
            var feet = RtsUiApi.world().getPlayerFeet();
            var fresh = StationRegistry.get().reinspectMachine(Minecraft.getMinecraft().theWorld, st.pos, feet);
            if (fresh == null || fresh.blast == null) {
                changed(zhEn("控制器已更换或不在范围内", "Controller changed or out of range"));
                return;
            }
            String reason = StationDiagnostics.restriction(fresh, rules, feet);
            changed(reason.isEmpty() ? fresh.blast.description() : reason);
        }));
        if (!restriction.isEmpty() && !restriction.equals(report.description()))
            details.add(new Info(zhEn("使用权限", "Access"), restriction, null));
        details.add(new Info(zhEn("线圈", "Coil"), report.baseHeat() > 0
                ? report.coil() + " · T" + report.coilTier() : zhEn("未知", "Unknown"), null));
        details.add(new Info(zhEn("基础炉温", "Base heat"), StationDiagnostics.heat(report.baseHeat()), null));
        details.add(new Info(zhEn("供电等级", "Power tier"), report.voltage() > 0
                ? StationDiagnostics.tier(st.tier) : zhEn("未知", "Unknown"), null));
        details.add(new Info(report.measured() ? zhEn("有效炉温", "Effective heat") : zhEn("推算炉温", "Calculated heat"),
                StationDiagnostics.heat(st.heatCapacity), null));
    }

    private record Info(String name, String value, Runnable choose) {}

    private void portGroup(List<Info> details, String label, List<BlockPos3> group) {
        details.add(new Info(label, group.size() + zhEn(" 个", ""), group.isEmpty() ? null : () -> {
            var choices = new ArrayList<LiquidWidgets.MenuOption>();
            int index = 0;
            for (var pos : group) {
                String title = label + " #" + (++index);
                choices.add(action(zhEn("定位 ", "Locate ") + title, () -> LineDiagram.locate(title, pos)));
            }
            popup(label, choices);
        }));
    }

    private void openLine(ProductionLine line) {
        if (tab != Tab.AREAS) switchTo(Tab.AREAS);
        lines().expand(line.id);
    }

    static String lineTitle(ProductionLine line) {
        String suffix = " " + line.machinePos;
        if (line.machinePos != null && line.name.length() > suffix.length() && line.name.endsWith(suffix))
            return line.name.substring(0, line.name.length() - suffix.length());
        return line.name;
    }

    private void lineMenu(ProductionLine line) {
        boolean removed = view == View.REMOVED;
        if (removed || canEditLine(line)) popup(lineTitle(line), lineActions(line, removed));
    }

    List<LiquidWidgets.MenuOption> lineActions(ProductionLine line, boolean removed) {
        if (removed) return List.of(action(lineRemovalLabel(false), Icon.BACK,
                () -> confirmLines(List.of(line), false)));
        return List.of(
                action(zhEn("编辑产线", "Edit line"), Icon.EDIT, () -> editLine(line)),
                action(lineToggleLabel(line), line.enabled ? Icon.PAUSE : Icon.RESUME, () -> toggleLine(line)),
                action(lineRemovalLabel(true), Icon.TRASH, () -> confirmLines(List.of(line), true)));
    }

    private static String lineRemovalLabel(boolean remove) {
        return remove ? zhEn("删除产线", "Delete line") : zhEn("还原产线", "Restore line");
    }

    private void confirmLines(List<ProductionLine> lines, boolean remove) {
        if (lines.isEmpty()) return;
        String title = lines.size() == 1 ? lineTitle(lines.get(0)) : zhEn("已选产线", "Selected lines") + " × " + lines.size();
        confirm(title, lineRemovalLabel(remove) + " × " + lines.size(),
                remove ? zhEn("释放设备和区域，可从「已删除」还原", "Release devices and areas. Restore from Deleted.")
                        : zhEn("重新检查设备和区域占用，保留原启停状态", "Recheck reservations and keep the original run state"),
                remove ? Icon.TRASH : Icon.BACK, () -> {
                    var result = lineApi.setLinesRemoved(lines, remove);
                    if (result.ok) batch = null;
                    changed(result.message);
                });
    }

    static String lineMode(ProductionLine line) {
        if (line.machinePos != null) return formatExternalIoBrief(line);
        if (line.outputPorts.isEmpty()) return line.region == null && !line.bufferChests.isEmpty()
                ? zhEn("缓冲箱 × ", "Buffers × ") + line.bufferChests.size() : zhEn("区域保护", "Protected area");
        return line.blackBoxRecipes.isEmpty() ? zhEn("持续生产", "Continuous production") : zhEn("按批加工", "Batch production");
    }

    private IWidget lineRow(CommanderWidgets k, ProductionLine line, int width, int height) {
        var p = k.colors;
        int art = Math.min(34, height - 8);
        var machine = LineDiagram.displayAt(line.machinePos);
        ItemKey item = line.passiveOutputs.isEmpty() ? null : line.passiveOutputs.get(0);
        if (item == null && !line.blackBoxRecipes.isEmpty() && !line.blackBoxRecipes.get(0).outputs.isEmpty())
            item = line.blackBoxRecipes.get(0).outputs.get(0).item;
        var stack = item == null ? MachineStatusPage.deviceIcon(machine) : ItemKeyAdapter.toStack(item);
        var output = item;
        String title = lineTitle(line);
        boolean removed = view == View.REMOVED;
        var press = inThisWorld(() -> {
            if (batch != null) batch.toggle(line);
            else openLine(line);
        });
        var menu = inThisWorld(() -> { if (batch == null) lineMenu(line); });
        var button = k.action(width, height, (w,h,over) -> {
            boolean chosen = batch == null ? line.id.equals(lines().selected()) : batch.checked(line);
            if (over) k.ui.hoverItem(output, stack);
            if (chosen || over) rect(0, 1, w, h - 2, 5, chosen ? p.trmAccentSoft() : p.hover);
            if (chosen) rect(0, 2, 3, h - 4, 1, p.accent);
            if (stack == null) com.gtnhrts.ui.glass.RtsIcons.draw(Icon.LINES, 8 + art / 2.0, h / 2d, 20, p.muted);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            int x = art + 14;
            String status = removed ? zhEn("已删除", "Deleted")
                    : lineStates.computeIfAbsent(line.id, ignored -> LineDiagram.status(line));
            if (batch != null && chosen) com.gtnhrts.ui.glass.RtsIcons.draw(Icon.CHECK, w - 14, h / 4d, 14, p.accent);
            strong(title, x, 3, w - x - 27, h / 2, 13, p.ink);
            text(lineMode(line), x, h / 2, w - x - 86, h / 2 - 1, 11, p.muted);
            int ink = removed || !line.enabled ? p.muted
                    : status.equals(ServerUtilitiesClaims.workspaceStatus()) ? p.trmWarn() : p.accent;
            right(status, w - 83, h / 2, 79, h / 2 - 1, 11, ink);
            if (over) k.tooltip(title + " · " + lineMode(line) + " · " + status);
        }, mouse -> {
            if (mouse == 0) press.run();
            if (mouse == 1) menu.run();
        });
        if (stack != null) button.child(display(item, stack, art).pos(7, (height - art) / 2));
        return button;
    }

    private boolean canEditLine(ProductionLine line) {
        if (ProductionLineStore.get().pending(line.id)) {
            toast.accept(zhEn("请等当前任务结束，上次修改才会生效", "Changes are pending until this order finishes"));
            return false;
        }
        if (lineApi.getLine(line.id) == line) return true;
        changed(zhEn("产线已变化，请重新选择", "The line changed. Select again."));
        return false;
    }

    private void editLine(ProductionLine line) {
        if (canEditLine(line)) editor.open(line);
    }

    private static String lineToggleLabel(ProductionLine line) {
        return line.enabled ? zhEn("暂停产线", "Pause line") : zhEn("恢复产线", "Resume line");
    }

    private void toggleLine(ProductionLine line) {
        if (canEditLine(line)) changed(lineApi.setLineEnabled(line.id, !line.enabled).message);
    }

    private void lineDetail(CommanderWidgets k, CommanderBounds area, ProductionLine line) {
        var p = k.colors;
        boolean pending = ProductionLineStore.get().pending(line.id);
        k.surface(area);
        var b = area.inset(k.pad);
        var title = b.top(34);
        boolean removed = view == View.REMOVED;
        k.title(title.before(116), lineTitle(line));
        k.paint(title.right(112), (w,h,over) -> right(removed ? zhEn("已删除", "Deleted")
                        : lineStates.computeIfAbsent(line.id, ignored -> LineDiagram.status(line)), 0, 0, w, h, 12,
                pending || !removed && line.enabled && ServerUtilitiesClaims.waitingForSync()
                        ? p.trmWarn() : !removed && line.enabled ? p.accent : p.muted));
        var footer = b.bottom(32);
        if (removed) {
            k.button(footer.right(118), lineRemovalLabel(false), Style.PRIMARY,
                    inThisWorld(() -> confirmLines(List.of(line), false)));
        } else if (pending) {
            k.paint(footer, (w,h,over) -> text(zhEn("合成结束后更新，离开世界前请确认已生效",
                    "Applies when the order finishes, in this session"), 0, 0, w, h, 12, p.trmWarn()));
        } else {
            k.button(footer.left(102), lineToggleLabel(line), null, Style.OUTLINE,
                    line.enabled ? zhEn("暂停后，专用设备仍留给这条产线", "Paused lines keep their ports") : null,
                    inThisWorld(() -> toggleLine(line)));
            k.button(footer.right(102), zhEn("编辑产线", "Edit line"), Style.PRIMARY, inThisWorld(() -> editLine(line)));
            k.icon(footer.before(108).right(29), Icon.TRASH, lineRemovalLabel(true),
                    inThisWorld(() -> confirmLines(List.of(line), true)));
        }
        var center = b.below(38).above(41);
        var graph = center.above(center.h() > 185 ? 53 : 0);
        var anchor = center.h() > 185 && (line.machinePos != null || line.region != null || !line.bufferChests.isEmpty()
                || line.inputPorts.stream().anyMatch(port -> !port.isAe2())
                || line.outputPorts.stream().anyMatch(port -> !port.isAe2())) ? line.getAnchorPos() : null;
        if (graph.h() >= 74) LineDiagram.build(k, graph, line, node -> {
            var actions = new ArrayList<LiquidWidgets.MenuOption>();
            actions.add(LiquidWidgets.MenuOption.item(node.detail(), false, null));
            if (node.offerLocate(anchor))
                actions.add(action(zhEn("定位", "Locate"), () -> LineDiagram.locate(node.title(), node.pos())));
            if (!removed && !pending) actions.add(action(zhEn("编辑产线", "Edit line"), () -> editLine(line)));
            popup(node.title(), actions);
        });
        if (center.h() > 185) {
            var note = center.bottom(50);
            k.paint(note, (w,h,hover) -> {
                String current = lineMode(line);
                String detail = "";
                var job = TaskManager.get().getActiveJob();
                if (job != null && !removed) {
                    for (var run : job.getRunningRunsSnapshot()) {
                        if (run.boundLine != line && (run.assignedStation == null || !line.ownsMachine(run.assignedStation.pos))) continue;
                        current = zhEn("正在合成 ", "Crafting ") + run.pendingLineOutput();
                        detail = job.getCurrentStepText();
                        break;
                    }
                }
                text(current, 0, 0, w - 70, detail.isBlank() ? h : 24, 13, p.ink);
                if (!detail.isBlank()) text(detail, 0, 24, w - 70, 24, 11, p.muted);
                if (hover) k.tooltip(detail.isBlank() ? current : current + " · " + detail);
            });
            if (anchor != null)
                k.button(note.right(66).inset(0, 9), zhEn("定位", "Locate"), Style.TEXT,
                        inThisWorld(() -> LineDiagram.locate(lineTitle(line), anchor)));
        }
    }

    private String deviceState(Device row) {
        if (ServerUtilitiesClaims.loadingChunks() && (row.reason() == Access.ATTACHMENT || row.reason() == Access.OUT_OF_RANGE))
            return ServerUtilitiesClaims.workspaceStatus();
        String state = switch (row.state()) {
            case REMOVED -> zhEn("已拉黑", "Blacklisted");
            case RUNNING -> zhEn("运行中", "Running");
            case UNKNOWN -> zhEn("状态未知", "No signal");
            case FAULT -> row.station().inspectionFailed() ? row.station().blast.description()
                    : row.reason() == Access.ATTACHMENT ? zhEn("异常 · 仓室不可用", "Fault · Port blocked")
                    : zhEn("异常 · 等待供能", "Fault · Needs power");
            default -> accessLabel(row);
        };
        if (row.removed()) return state;
        var pos = row.station().pos;
        var proxy = proxyByMachine.get(pos);
        String owner = row.storage() ? ioPortOwner.getOrDefault(pos, ioPortOwner.get(row.partner()))
                : proxy == null ? null : lineTitle(proxy);
        return owner == null ? state : state + " · " + owner;
    }

    private void confirmDevices(List<Device> devices, boolean remove) {
        if (devices.isEmpty()) return;
        boolean boxes = devices.get(0).storage();
        String caption = RegionAction.devices(boxes, remove).label() + " × " + devices.size();
        String effect = remove ? zhEn("保留方块，可在黑名单解除拉黑", "Keep blocks in place. Unblock under Blacklist.")
                : zhEn("仅解除选中设备的拉黑，保留其他限制和产线保护", "Unblock this selection only. Other restrictions stay.");
        confirm(devices.size() == 1 ? devices.get(0).name() : caption, caption, effect,
                remove ? Icon.LOCK : Icon.UNLOCK, () -> changeDevices(devices, remove));
    }

    private Set<BlockPos3> occupiedDevices(boolean storage) {
        var manager = TaskManager.get();
        var active = manager.getActiveJob();
        var target = manager.getHighlightedTarget();
        var projection = manager.getActiveProjection();
        var demolition = manager.getActiveDemolition();
        if (projection != null || demolition != null) {
            var player = Minecraft.getMinecraft().thePlayer;
            int dimension = projection != null ? projection.dimensionId : demolition.dimensionId;
            if (player == null || player.dimension != dimension) target = null;
        }
        var station = target == null ? null : StationRegistry.get().discoveredAt(target);
        return DeviceAccess.occupied(rules, storage, station, active == null ? List.of() : active.recoveryRuns());
    }

    private void changeDevices(List<Device> devices, boolean remove) {
        var registry = StationRegistry.get();
        boolean boxes = devices.get(0).storage();
        var result = DeviceAccess.changeRemoved(rules, devices, boxes, remove, RtsUiApi.world().getPlayerFeet(), registry::discoveredAt,
                boxes ? registry.networkEntrances() : Map.of(), occupiedDevices(boxes)::contains);
        String message = (remove ? zhEn("已拉黑", "Blacklisted") : zhEn("已解除拉黑", "Unblocked")) + " × " + result.changed();
        if (result.stale() > 0) message += zhEn(" · 设备有变化，已跳过 ", " · Changed, skipped ") + result.stale();
        if (result.busy() > 0) message += zhEn(" · 使用中，已跳过 ", " · In use, skipped ") + result.busy();
        if (result.restricted() > 0) message += zhEn(" · 仍受其他限制 ", " · Still restricted ") + result.restricted();
        if (result.changed() > 0) {
            batch = null;
            if (!remove) rescan();
        }
        changed(message);
    }

    private static String formatExternalIoBrief(ProductionLine pl) {
        int inN = pl.inputPorts.size();
        int outN = pl.outputPorts.size();
        String inText = inN > 0 ? zhEn("进料口 × ", "In×") + inN : zhEn("直接投料", "Direct-in");
        String outText = outN > 0 ? zhEn("出料口 × ", "Out×") + outN : zhEn("直接取出", "Direct-out");
        var parts = new ArrayList<String>();
        if (!pl.setup.peers().isEmpty()) parts.add((1 + pl.setup.peers().size()) + zhEn(" 台", " machines"));
        if (inN + outN > 0) parts.add(inText + "/" + outText);
        if (!pl.bufferChests.isEmpty()) parts.add(zhEn("缓冲箱 ×", "Buffers ×") + pl.bufferChests.size());
        if (!pl.setup.supplies().isEmpty()) parts.add(zhEn("保留物品 ×", "Supplies ×") + pl.setup.supplies().size());
        if (pl.setup.circuit() >= 0) parts.add(zhEn("电路 #", "Circuit #") + pl.setup.circuit());
        if (!pl.setup.outputs().isEmpty()) parts.add(zhEn("指定产物", "Dedicated"));
        if (pl.setup.waste() != null) parts.add(zhEn("废液处理", "Waste"));
        return parts.isEmpty() ? inText + "/" + outText : String.join(" · ", parts);
    }

    private String accessLabel(Device row) {
        return switch (row.reason()) {
            case OUTSIDE_AREA -> zhEn("基地范围外", "Outside area");
            case MACHINE_DENIED, STORAGE_DENIED -> zhEn("已停用", "Denied");
            case PROTECTED -> zhEn("受保护", "Protected");
            case LINE -> zhEn("产线专用", "Reserved");
            case NOT_LISTED -> row.storage() ? zhEn("未指定", "Not selected") : zhEn("尚未允许使用", "Not allowed yet");
            case OUT_OF_RANGE -> zhEn("超出范围", "Too far");
            case ATTACHMENT -> zhEn("仓室不可用", "Port blocked");
            case TRANSFER_DISABLED -> row.transfersPaused()
                    ? zhEn("暂停存取", "Transfers paused") : zhEn("禁止存取", "Disabled");
            case WIRELESS_DISABLED -> zhEn("无线终端已关闭", "Offline");
            case UNKNOWN -> zhEn("待确认", "Unknown");
            case ALLOWED -> row.fetch() != row.deposit()
                    ? (row.fetch() ? zhEn("只取", "Take only") : zhEn("只存", "Put only")) : zhEn("可用", "Usable");
        };
    }

    private void closeStorageOptions() {
        storageEditor = null;
        if (priorityInput != null) {
            priorityInput.onEnter = null;
            if (priorityInput.id.equals(ui.getFocusedInputId())) ui.setFocusedInputId(null);
        }
    }

    private void openStorageOptions(List<Device> targets) {
        if (targets.isEmpty()) return;
        if (targets.stream().anyMatch(row -> !row.storage() || row.removed()
                || WorldStation.isZeroWalkVirtualStorage(row.station().pos))) {
            toast.accept(zhEn("请只选择实体仓储", "Select physical storage only"));
            return;
        }
        String openedIn = worldId;
        ui.setFocusedInputId(null);
        storageEditor = new StorageOptionsEditor(List.copyOf(targets), rules, priorityInput, this::closeStorageOptions,
                (directions, priority) -> {
                    if (storageEditor == null) return;
                    rules.ensureLoadedCurrent();
                    if (!java.util.Objects.equals(openedIn, rules.worldId())) {
                        closeStorageOptions();
                        return;
                    }
                    var registry = StationRegistry.get();
                    var occupied = occupiedDevices(true);
                    var networks = registry.networkEntrances();
                    for (Device row : targets) {
                        var pos = row.station().pos;
                        if (!DeviceAccess.sameDevice(row, registry.discoveredAt(pos), rules.chestPartner(pos), networks.get(pos))
                                || rules.isRemovedHere(pos, true)) {
                            closeStorageOptions();
                            changed(zhEn("容器已变化，请重新选择", "Storage changed. Select again."));
                            return;
                        }
                        if (occupied.contains(pos) || row.partner() != null && occupied.contains(row.partner())) {
                            toast.accept(zhEn("容器使用中，请稍后重试", "Container in use. Try again later."));
                            return;
                        }
                    }
                    if (!rules.setStorageOptions(targets.stream().map(row -> row.station().pos).toList(),
                            directions.fetch(), directions.deposit(), priority)) {
                        toast.accept(zhEn("未能保存仓储设置", "Could not save storage settings"));
                        return;
                    }
                    closeStorageOptions();
                    batch = null;
                    rescan();
                }, toast);
    }

    private void storageOptions(Device row, List<LiquidWidgets.MenuOption> options) {
        var pos = row.station().pos;
        String label = zhEn("用途与优先级", "Use and priority") + " · " + StorageOptionsEditor.label(rules.transferMode(pos))
                + " · " + rules.depositPriority(pos);
        options.add(action(label, Icon.SETTINGS, () -> openStorageOptions(List.of(row))));
        if (rules.onlyListedStorage() && row.reason() != Access.NOT_LISTED && rules.isInStorageWhitelist(pos)) {
            options.add(action(zhEn("取消指定", "Unselect storage"), () -> {
                var registry = StationRegistry.get();
                if (TaskManager.get().terminalBusy() || TaskManager.get().hasWorkspaceOperations()
                        || !rules.onlyListedStorage() || !rules.isInStorageWhitelist(pos)
                        || !DeviceAccess.sameDevice(row, registry.discoveredAt(pos), rules.chestPartner(pos),
                                registry.networkEntrances().get(pos))) {
                    changed(zhEn("仓储状态有变化或正在使用，请稍后重试", "Storage changed or is in use. Try again."));
                    return;
                }
                if (rules.setStorageListed(pos, false)) {
                    changed(zhEn("已取消指定，其他仓储权限不变", "Unselected. Other storage permissions are unchanged."));
                    rescan();
                } else toast.accept(zhEn("未能保存指定仓储", "Could not save storage selection"));
            }));
        }
    }

    private void stationMenu(Device row) {
        var st = row.station();
        var options = new ArrayList<LiquidWidgets.MenuOption>();
        boolean box = st.type == StationType.STORAGE;
        if (!row.removed()) {
            if (canConfigure(st)) options.add(action(proxyByMachine.containsKey(st.pos)
                    ? zhEn("编辑产线", "Edit line") : zhEn("设置产线", "Set up production"), () -> configure(st)));
            if (st.type == StationType.GT_MULTIBLOCK)
                options.add(action(zhEn("调整仓室", "Adjust ports"), () -> openPorts(st.pos)));
            if (st.pos.equals(rules.disposalTank()))
                options.add(action(zhEn("解除废液罐绑定", "Unbind waste tank"), () -> rules.setDisposalTank(null)));
            if (box && !WorldStation.isZeroWalkVirtualStorage(st.pos)) storageOptions(row, options);
            if (row.reason() == Access.NOT_LISTED) {
                options.add(action(box ? zhEn("指定此仓储", "Use this storage") : zhEn("允许使用", "Allow this device"),
                        () -> allow(row)));
                options.add(action(zhEn("查看使用限制", "Review restrictions"),
                        () -> explain(DeviceAccess.restriction(rules, box))));
            }
            if (!WorldStation.isZeroWalkVirtualStorage(st.pos)) {
                options.add(action(zhEn("前往此处", "Walk here"), () ->
                        ui.runStandalone(mx, my, zhEn("前往此处", "walk here"),
                                inThisWorld(() -> {
                                    if (claimsReady()) toast.accept(RtsUiApi.crafting().walkToStation(st.pos).message);
                                }))));
            }
        }
        options.add(action(row.removed() ? zhEn("解除拉黑", "Unblock") : zhEn("拉黑", "Blacklist"),
                row.removed() ? Icon.UNLOCK : Icon.LOCK, () -> changeDevices(List.of(row), !row.removed())));
        popup(row.name(), options);
    }

    private void showDevice(WorldStation station) {
        browser().drawer.expand(station.pos);
        resetDeviceDetails();
    }

    private void resetDeviceDetails() {
        ui.setScrollOffset("workspace_info", 0);
        nextStock = 0;
    }

    private IWidget blockedRow(CommanderWidgets k, RemovedArea area, String counts, int width) {
        var r = area.region();
        String type = area.storage() ? zhEn("仓储区", "Storage") : zhEn("机器区", "Machines");
        String key = "blocked:" + area.storage() + ":" + System.identityHashCode(r);
        String title = type + " · " + r.label;
        String bounds = StorageListRow.bounds(r);
        var card = new com.cleanroommc.modularui.widget.ParentWidget<>().size(width, 88).invisible();
        var header = Flow.row().size(width,48);
        header.child(k.action(width - 102,48,(w,h,over) -> {
            boolean located = ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key);
            if (located) rect(0,4,3,40,1,k.colors.accent);
            strong(title,6,1,w - 10,22,13,located ? k.colors.accent : area.enabled() ? k.colors.ink : k.colors.muted);
            text(bounds,6,23,w - 10,21,11,k.colors.muted);
            if (over) ui.deferTooltip(title, bounds + " · " + counts, mx, my);
        },null));
        header.child(icon(k, Icon.TARGET, zhEn("定位或取消高亮", "Locate or clear highlight"), inThisWorld(() -> {
            var mc = Minecraft.getMinecraft();
            if (ProjectionRenderer.isLocated(mc, key)) ProjectionRenderer.clearLocatedMark();
            else {
                ProjectionRenderer.locate(mc, key, r, false);
                Builder3DHud.GlobalToastBus.post(title + "  " + bounds);
                if (mc.currentScreen instanceof LiquidCommanderScreen screen) screen.requestAnimatedClose();
            }
        })));
        header.child(icon(k, Icon.EDIT, zhEn("重命名", "Rename"), inThisWorld(() -> {
            editingArea = area;
            renaming = new StorageListRow(area.storage() ? Kind.BLACKLIST : Kind.MACHINE_DENY, null, r);
            rename.value = r.label;
            ui.setFocusedInputId(rename.id);
            rename.caretPos = rename.value.length();
            rename.allSelected = true;
        })));
        header.child(icon(k, Icon.TRASH, zhEn("解除拉黑", "Unblock"), () ->
                confirm(title + " " + bounds, zhEn("解除区域拉黑", "Unblock area"),
                        zhEn("其他区域和单点限制不变", "Keep other areas and individual blocks"), Icon.TRASH, () -> {
                            if (!rules.deleteRemovedArea(area)) {
                                changed(zhEn("区域未删除，请刷新后重试", "Refresh and try again."));
                                return;
                            }
                            if (ProjectionRenderer.isLocated(Minecraft.getMinecraft(), key)) ProjectionRenderer.clearLocatedMark();
                            rescan();
                        })));
        card.child(header);
        var controls = Flow.row().size(width, 36).pos(0, 48);
        int cell = Math.min(74, width / 4);
        controls.child(k.action(width - 3 * cell, 36, (w,h,over) -> {
            text(counts, 6, 0, w - 9, h, 11, k.colors.muted);
            if (over) k.tooltip(counts);
        }, null));
        controls.child(permission(k, area, true, cell));
        controls.child(permission(k, area, false, cell));
        controls.child(k.action(cell, 36, (w,h,over) -> {
            rect(2,4,w - 4,h - 8,4,over ? k.colors.hover : k.colors.surface);
            center(area.enabled() ? zhEn("暂停", "Pause") : zhEn("恢复", "Resume"), 0,0,w,h,12,
                    area.enabled() ? k.colors.ink : k.colors.accent);
        }, b -> {
            if (b == 0) inThisWorld(() -> toggleArea(area, !area.enabled(), area.allowFetch(), area.allowDeposit())).run();
        }));
        card.child(controls);
        return card;
    }
}
