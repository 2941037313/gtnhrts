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
import com.gtnhrts.world.StorageAccessConfig.MachineMode;
import com.gtnhrts.world.StorageAccessConfig.MachineRule;
import com.gtnhrts.world.StorageAccessConfig.StorageFilterMode;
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

/**
 * 合并后的「工作区」页：整合原「工作区」与「产线」为 3 个清晰分组：
 * <ul>
 *   <li>{@link Tab#MACHINES}：机器白/黑名单、单机外置 IO（支持单边与多进/多出）、多方块世界点选/列表绑定；</li>
 *   <li>{@link Tab#STORAGE}：仓储范围、名单与取/存方向，并标注被外置 IO 绑定的进/出料箱；</li>
 *   <li>{@link Tab#AREAS}：工作区、被动保护、黑箱产线与区域/单点名单保护统一管理。</li>
 * </ul>
 */
final class WorkAreaPage {
    enum Tab { MACHINES, STORAGE, AREAS }

    private static final UnifiedBindDraft.Mode[] AREA_CREATE_MODES = {
            UnifiedBindDraft.Mode.AREA_BOTH,
            UnifiedBindDraft.Mode.AREA_MACHINES,
            UnifiedBindDraft.Mode.AREA_STORAGE,
            UnifiedBindDraft.Mode.LINE_PASSIVE,
            UnifiedBindDraft.Mode.LINE_BLACK_BOX,
            UnifiedBindDraft.Mode.REGION_MACHINE_ALLOW,
            UnifiedBindDraft.Mode.REGION_MACHINE_DENY,
            UnifiedBindDraft.Mode.REGION_STORAGE_ALLOW,
            UnifiedBindDraft.Mode.REGION_STORAGE_DENY
    };

    private record AreaEntry(WorkArea workArea, int areaIndex, ProductionLine line, StorageListRow mark) {
        int category() {
            if (workArea != null) return 1; // 工作区
            if (line != null) {
                return line.mode == ProductionLine.Mode.PASSIVE ? 2
                        : (line.mode == ProductionLine.Mode.BLACK_BOX ? 3 : 4);
            }
            if (mark != null && mark.kind() == Kind.PASSIVE) return 2; // 旧被动保护归入同一分类
            return 4; // 名单规则
        }
    }

    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Runnable enterBuilder;
    private final Runnable startBinding;
    private final Consumer<UnifiedBindDraft> startUnifiedBinding;
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private final StorageUiApi storage = StorageUiApi.get();
    private final ProductionLineUiApi lineApi = RtsUiApi.lines();

    private Tab tab = Tab.MACHINES;
    private int createModeIdx = 0; // 默认综合工作区
    private boolean editing, coordinates;
    private int filter;
    private StorageListRow renaming;
    private LiquidWidgets.TextInput rename;
    private final Map<BlockPos3, String> stationNames = new HashMap<>();
    private final Map<BlockPos3, ProductionLine> proxyByMachine = new HashMap<>();
    private final Map<BlockPos3, String> ioPortOwner = new HashMap<>();
    private LiquidWidgets.TextInput name, cornerA, cornerB, search;
    private List<WorkArea> areas = List.of();
    private List<ProductionLine> allLines = List.of();
    private List<StorageListRow> marks = List.of();
    private List<String> areaCounts = List.of();
    private List<AreaEntry> areaEntries = List.of();
    private List<AreaEntry> visibleAreaEntries = List.of();
    private List<StationRow> stations = List.of();
    private List<StationRow> visible = List.of();
    private int machines, usable, containers, readable;
    private String lastFilter, worldId;
    private int revision;
    private long refreshAt;
    private boolean scanning;
    private RtsTheme.Palette palette;
    private RtsTrueTypeFont bold, sub;
    private int x, y, w, bottom, mx, my;

    WorkAreaPage(LiquidWidgets ui, Consumer<String> toast, Runnable enterBuilder,
                 Runnable startBinding, Consumer<UnifiedBindDraft> startUnifiedBinding) {
        this.ui = ui;
        this.toast = toast;
        this.enterBuilder = enterBuilder;
        this.startBinding = startBinding;
        this.startUnifiedBinding = startUnifiedBinding;
    }

    void registerInputs() {
        name = ui.registerInput("wa_name", "", zhEn("区域或产线名称（可选）", "Area or line name (optional)"), 36);
        cornerA = ui.registerInput("wa_a", "", zhEn("角点 A  x,y,z", "Corner A  x,y,z"), 38);
        cornerB = ui.registerInput("wa_b", "", zhEn("角点 B  x,y,z", "Corner B  x,y,z"), 38);
        cornerA.imeEnabled = cornerB.imeEnabled = false;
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
    }

    void locate(WorldStation station) {
        switchTo(station.type == StationType.STORAGE ? Tab.STORAGE : Tab.MACHINES);
        search.value = station.pos.toString();
    }

    Tab selectedTab() { return tab; }

    void switchTo(Tab target) {
        if (target == null) target = Tab.MACHINES;
        if (tab != target && name != null) name.value = cornerA.value = cornerB.value = "";
        tab = target;
        portEditor = false;
        controller = null;
        renaming = null;
        editing = coordinates = false;
        filter = 0;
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
            name.value = cornerA.value = cornerB.value = search.value = "";
            switchTo(Tab.MACHINES);
        }
        worldId = rules.worldId();
        scanning = busy;
        refreshAt = now + 850;
        areas = rules.getWorkAreas();
        allLines = ProductionLineStore.get().getAllLines();
        marks = StorageListRow.all(storage, rules);
        marks.sort(java.util.Comparator.comparing(row -> row.region() == null));
        revision = rules.getRevision();

        BlockPos3 feet = RtsUiApi.world().getPlayerFeet();
        if (!busy && tab == Tab.MACHINES) {
            StationRegistry.get().refreshSyncedMachines(Minecraft.getMinecraft().theWorld, feet);
        }
        List<StationRow> rows = new ArrayList<>();
        stationNames.clear();
        machines = usable = containers = readable = 0;
        for (WorldStation station : StationRegistry.get().getDiscoveredStationsForManagement(feet)) {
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

        // 映射单机外置 IO 到对应机器与仓储箱子
        proxyByMachine.clear();
        ioPortOwner.clear();
        List<ProductionLine> orphanProxies = new ArrayList<>();
        for (ProductionLine pl : allLines) {
            if (pl == null || pl.mode != ProductionLine.Mode.SINGLE_MACHINE_PROXY) continue;
            if (pl.machinePos != null) {
                proxyByMachine.put(pl.machinePos, pl);
                String ownerName = stationNames.getOrDefault(pl.machinePos, pl.name);
                for (ProductionLine.PortBinding in : pl.inputPorts) {
                    if (!in.isAe2() && in.pos != null) {
                        ioPortOwner.put(in.pos, zhEn("外置进料 · ", "Ext In · ") + ownerName);
                    }
                }
                for (ProductionLine.PortBinding out : pl.outputPorts) {
                    if (!out.isAe2() && out.pos != null) {
                        ioPortOwner.put(out.pos, zhEn("外置出料 · ", "Ext Out · ") + ownerName);
                    }
                }
                if (!stationNames.containsKey(pl.machinePos)) {
                    orphanProxies.add(pl);
                }
            } else {
                orphanProxies.add(pl);
            }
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

        // 汇总「区域与保护」条目：工作区 -> 被动保护/黑箱产线 -> 旧区域/单点名单保护（外加未加载主机的外置 IO）
        List<AreaEntry> combined = new ArrayList<>();
        for (int i = 0; i < areas.size(); i++) {
            combined.add(new AreaEntry(areas.get(i), i, null, null));
        }
        for (ProductionLine pl : allLines) {
            if (pl == null || pl.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY) continue;
            combined.add(new AreaEntry(null, -1, pl, null));
        }
        for (ProductionLine pl : orphanProxies) {
            combined.add(new AreaEntry(null, -1, pl, null));
        }
        for (StorageListRow mark : marks) {
            combined.add(new AreaEntry(null, -1, null, mark));
        }
        areaEntries = combined;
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
        heading.draw(title, x, top + 3, palette.ink);
        int right = x + w;
        if (tab == Tab.MACHINES) {
            int widthPorts = w >= 360 ? 114 : 32;
            right -= widthPorts + 6;
            Runnable worldMb = inThisWorld(() -> startUnifiedBinding.accept(UnifiedBindDraft.multiblock()));
            Runnable listMb = inThisWorld(() -> openPorts(null));
            String label = zhEn("绑定多方块", "Bind multi");
            if (widthPorts == 32) {
                if (ui.drawIconTextButton(right + 6, top, 32, 32, Icon.PIN, "", "primary", mx, my, worldMb, listMb)) {
                    ui.deferTooltip(zhEn("左键世界点选多联多方块（滚轮切控制器/仓室）", "LMB: pick controllers & ports in world"),
                            zhEn("右键打开多方块列表查看或解绑", "RMB: open list editor"), mx, my);
                }
            } else {
                if (ui.drawIconTextButton(right + 6, top, widthPorts, 32, Icon.PIN, label, "primary", mx, my, worldMb, listMb)) {
                    ui.deferTooltip(zhEn("左键世界点选多联多方块（滚轮切控制器/仓室）", "LMB: pick controllers & ports in world"),
                            zhEn("右键打开多方块列表查看或解绑", "RMB: open list editor"), mx, my);
                }
            }
        }
        if (tab == Tab.AREAS) {
            right -= 38;
            String add = zhEn("新建区域/保护", "Add area or rule");
            ui.icon(right + 6, top, 32, editing ? Icon.CLOSE : Icon.PLUS, editing ? "on" : "primary",
                    editing ? zhEn("收起新建栏", "Close editor") : add, mx, my, () -> editing = !editing);
        }
        int bindWidth = right - x >= 280 ? 112 : 32;
        int bindX = right - 38 - bindWidth;
        if (tab == Tab.MACHINES || tab == Tab.STORAGE) {
            String count = tab == Tab.MACHINES ? usable + "/" + machines + zhEn(" 可用", " usable")
                    : readable + "/" + containers + zhEn(" 可取", " readable");
            int cx = x + 12 + (int) Math.ceil(heading.width(title));
            if (cx + sub.width(count) < bindX - 8) sub.draw(count, cx, top + 9, palette.muted);
        }
        Runnable bind = inThisWorld(() -> {
            UnifiedBindDraft draft = switch (tab) {
                case MACHINES -> UnifiedBindDraft.machines();
                case STORAGE -> UnifiedBindDraft.storage();
                case AREAS -> UnifiedBindDraft.areas(AREA_CREATE_MODES[createModeIdx], name.value);
            };
            startUnifiedBinding.accept(draft);
        });
        if (ui.drawIconTextButton(bindX, top, bindWidth, 32, Icon.TARGET,
                bindWidth == 32 ? "" : zhEn("点选绑定", "Bind blocks"), "ghost", mx, my, bind, this::targetMenu)) {
            ui.deferTooltip(bindButtonHint(), zhEn("右键快捷设置准星方块", "Right-click to edit targeted block"), mx, my);
        }
        ui.icon(right - 32, top, 32, Icon.REFRESH, scanning ? "on" : "text",
                scanning ? zhEn("正在扫描", "Scanning") : zhEn("重新扫描机器和容器", "Rescan machines and storage"),
                mx, my, () -> {
                    if (!scanning) ClientWarmupManager.get().requestStationScan(Minecraft.getMinecraft());
                    refreshAt = 0;
                });
        String[] tabs = {zhEn("机器", "Machines"), zhEn("仓储", "Storage"), zhEn("区域与保护", "Areas & Rules")};
        ui.drawTabs("work_tabs", x, top + 36, w, 32, tabs, tab.ordinal(), mx, my, i -> switchTo(Tab.values()[i]));
        switch (tab) {
            case MACHINES -> {
                if (portEditor) drawPorts();
                else drawStations(false);
            }
            case STORAGE -> drawStations(true);
            case AREAS -> drawUnifiedAreas();
        }
    }

    private String bindButtonHint() {
        return switch (tab) {
            case MACHINES -> zhEn("左键连选机器（滚轮切白/黑名单，单机时滚轮可绑进/出料口）",
                    "Pick machines (wheel: allow/deny, or IO ports for 1 machine)");
            case STORAGE -> zhEn("左键连选容器（滚轮切白/黑名单与只取/只存/禁存取）",
                    "Pick containers (wheel: allow/deny/take/store/disable)");
            case AREAS -> zhEn("左键选对角点（滚轮切工作区 / 被动保护 / 黑箱产线 / 名单区）",
                    "Pick 2 corners (wheel switches work area / passive / black-box / rules)");
        };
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

    private static String[] areaCreateLabels() {
        String[] out = new String[AREA_CREATE_MODES.length];
        for (int i = 0; i < AREA_CREATE_MODES.length; i++) out[i] = AREA_CREATE_MODES[i].label();
        return out;
    }

    // =========================================================================
    //  区域与保护（合并工作区 + 被动保护 + 黑箱产线 + 区域/单点名单）
    // =========================================================================

    private void drawUnifiedAreas() {
        int top = drawAreaCreator();
        String[] labels = {
                zhEn("全部", "All"),
                zhEn("工作区", "Work areas"),
                zhEn("被动保护", "Passive"),
                zhEn("黑箱产线", "Black-Box"),
                zhEn("名单规则", "Rules")
        };
        ui.drawDropdown("wa_area_filter", x, top, 114, 32, labels[filter], labels, filter, mx, my, this::setFilter);
        ui.drawTextInputWithIcon(search, x + 122, top, w - 162, 32, Icon.SEARCH);
        ui.icon(x + w - 32, top, 32, Icon.TRASH, "text", zhEn("批量清除规则", "Clear rules"), mx, my, this::clearMenu);

        filterAreaEntries();
        String empty = areaEntries.isEmpty()
                ? zhEn("点击「点选绑定」（滚轮切换类型）或右上角 + 新建工作区、被动保护与名单。",
                "Use Bind blocks (wheel switches type) or + to add areas, protection, or rules.")
                : zhEn("没有匹配的区域或规则", "No matching entries");

        list(top + 40, visibleAreaEntries.size(), empty, (i, ry) -> {
            AreaEntry entry = visibleAreaEntries.get(i);
            if (entry.workArea() != null) drawWorkAreaRow(entry.workArea(), entry.areaIndex(), ry);
            else if (entry.line() != null) drawProductionLineRow(entry.line(), ry);
            else if (entry.mark() != null) drawMarkRow(entry.mark(), ry);
        });
    }

    private int drawAreaCreator() {
        if (!editing) return y;
        String[] choices = areaCreateLabels();
        int kindWidth = Math.min(138, w - 124);
        int end = x + w;
        ui.drawDropdown("wa_create_kind", x, y, kindWidth, 32, choices[createModeIdx], choices,
                createModeIdx, mx, my, index -> createModeIdx = index);
        int left = x + kindWidth + 8;
        int drawWidth = w >= 390 ? Math.min(112, (w - kindWidth - 52) / 2) : 32;
        int drawX = end - drawWidth;
        int bindX = drawX - drawWidth - 6;
        int editX = bindX - 38;
        boolean stacked = editX - left < 90;
        if (stacked) ui.drawTextInputWithIcon(name, x, y + 40, w, 32, null);
        else ui.drawTextInputWithIcon(name, left, y, editX - left - 8, 32, null);
        ui.icon(editX, y, 32, Icon.EDIT, coordinates ? "on" : "ghost",
                coordinates ? zhEn("收起坐标", "Hide coordinates") : zhEn("输入坐标", "Enter coordinates"),
                mx, my, () -> coordinates = !coordinates);
        UnifiedBindDraft.Mode chosen = AREA_CREATE_MODES[createModeIdx];
        Runnable bind = inThisWorld(() -> startUnifiedBinding.accept(UnifiedBindDraft.areas(chosen, name.value)));
        Runnable draw3d = inThisWorld(() -> {
            prepareLegacyRegionDraft(chosen, name.value);
            enterBuilder.run();
        });
        if (drawWidth == 32) {
            ui.icon(bindX, y, 32, Icon.TARGET, "ghost", zhEn("点选绑定", "Bind blocks"), mx, my, bind);
            ui.icon(drawX, y, 32, Icon.CUBE_3D, "primary", zhEn("在 3D 视图框选", "Draw in 3D"), mx, my, draw3d);
        } else {
            ui.drawIconTextButton(bindX, y, drawWidth, 32, Icon.TARGET, zhEn("点选绑定", "Bind blocks"), "ghost", mx, my, bind, null);
            ui.drawIconTextButton(drawX, y, drawWidth, 32, Icon.CUBE_3D, zhEn("3D 框选", "Draw in 3D"), "primary", mx, my, draw3d, null);
        }
        int coordinateY = y + (stacked ? 80 : 40);
        if (!coordinates) return coordinateY;
        int cw = (w - 48) / 2;
        ui.drawTextInputWithIcon(cornerA, x, coordinateY, cw, 32, null);
        ui.drawTextInputWithIcon(cornerB, x + 8 + cw, coordinateY, cw, 32, null);
        ui.icon(end - 32, coordinateY, 32, Icon.SAVE, "primary", zhEn("保存区域", "Save area"), mx, my,
                inThisWorld(() -> saveAreaFromCoordinates(chosen)));
        return coordinateY + 40;
    }

    private static void prepareLegacyRegionDraft(UnifiedBindDraft.Mode mode, String rawName) {
        String nm = rawName == null ? "" : rawName.trim();
        switch (mode) {
            case AREA_MACHINES -> RegionDrawDraft.beginWorkArea(nm, AreaScope.MACHINES);
            case AREA_STORAGE -> RegionDrawDraft.beginWorkArea(nm, AreaScope.STORAGE);
            case AREA_BOTH -> RegionDrawDraft.beginWorkArea(nm, AreaScope.BOTH);
            case LINE_PASSIVE -> RegionDrawDraft.beginProductionLine(nm.isEmpty() ? mode.label() : nm, ProductionLine.Mode.PASSIVE);
            case LINE_BLACK_BOX -> RegionDrawDraft.beginProductionLine(nm.isEmpty() ? mode.label() : nm, ProductionLine.Mode.BLACK_BOX);
            case REGION_MACHINE_ALLOW -> RegionDrawDraft.beginStorageRegion(RegionDrawDraft.TargetKind.MACHINE_WHITELIST, nm);
            case REGION_MACHINE_DENY -> RegionDrawDraft.beginStorageRegion(RegionDrawDraft.TargetKind.MACHINE_BLACKLIST, nm);
            case REGION_STORAGE_ALLOW -> RegionDrawDraft.beginStorageRegion(RegionDrawDraft.TargetKind.STORAGE_WHITELIST, nm);
            case REGION_STORAGE_DENY -> RegionDrawDraft.beginStorageRegion(RegionDrawDraft.TargetKind.STORAGE_BLACKLIST, nm);
            default -> RegionDrawDraft.beginWorkArea(nm, AreaScope.BOTH);
        }
    }

    private void saveAreaFromCoordinates(UnifiedBindDraft.Mode mode) {
        BlockPos3 a = LiquidCommanderPages.parsePos(cornerA.value, null);
        BlockPos3 b = LiquidCommanderPages.parsePos(cornerB.value, null);
        if (a == null || b == null) {
            toast.accept(zhEn("两个角点都需要填写 x,y,z", "Enter x,y,z for both corners"));
            return;
        }
        String label = name.value.isBlank() ? mode.label() : name.value.trim();
        UiActionResult res;
        switch (mode) {
            case AREA_MACHINES -> res = rules.addWorkArea(label, AreaScope.MACHINES, a, b)
                    ? UiActionResult.ok(zhEn("已保存工作区 · ", "Saved area · ") + label)
                    : UiActionResult.fail(zhEn("该工作区已存在", "Area already exists"));
            case AREA_STORAGE -> res = rules.addWorkArea(label, AreaScope.STORAGE, a, b)
                    ? UiActionResult.ok(zhEn("已保存工作区 · ", "Saved area · ") + label)
                    : UiActionResult.fail(zhEn("该工作区已存在", "Area already exists"));
            case AREA_BOTH -> res = rules.addWorkArea(label, AreaScope.BOTH, a, b)
                    ? UiActionResult.ok(zhEn("已保存工作区 · ", "Saved area · ") + label)
                    : UiActionResult.fail(zhEn("该工作区已存在", "Area already exists"));
            case LINE_PASSIVE -> res = lineApi.createLineInRegion(label, ProductionLine.Mode.PASSIVE, a, b);
            case LINE_BLACK_BOX -> res = lineApi.createLineInRegion(label, ProductionLine.Mode.BLACK_BOX, a, b);
            case REGION_MACHINE_ALLOW -> {
                rules.addMachineRegion(MachineRule.WHITELIST, label, a, b);
                res = UiActionResult.ok(zhEn("已保存 · ", "Saved · ") + label);
            }
            case REGION_MACHINE_DENY -> {
                rules.addMachineRegion(MachineRule.BLACKLIST, label, a, b);
                res = UiActionResult.ok(zhEn("已保存 · ", "Saved · ") + label);
            }
            case REGION_STORAGE_ALLOW -> {
                storage.addWhitelistRegion(label, a, b);
                res = UiActionResult.ok(zhEn("已保存 · ", "Saved · ") + label);
            }
            case REGION_STORAGE_DENY -> {
                storage.addBlacklistRegion(label, a, b);
                res = UiActionResult.ok(zhEn("已保存 · ", "Saved · ") + label);
            }
            default -> res = UiActionResult.fail(zhEn("不支持的类型", "Unsupported mode"));
        }
        if (res.ok) areaSaved();
        changed(res.message);
    }

    private void filterAreaEntries() {
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        String key = "areas/" + filter + "/" + q;
        if (key.equals(lastFilter)) return;
        lastFilter = key;
        visibleAreaEntries = areaEntries.stream()
                .filter(e -> filter == 0 || e.category() == filter)
                .filter(e -> q.isEmpty() || areaEntryMatches(e, q))
                .toList();
        if (renaming != null && visibleAreaEntries.stream().noneMatch(e -> renaming.equals(e.mark()))) {
            renaming = null;
        }
    }

    private boolean areaEntryMatches(AreaEntry e, String q) {
        if (e.workArea() != null) {
            return e.workArea().region().label.toLowerCase(Locale.ROOT).contains(q)
                    || StorageListRow.bounds(e.workArea().region()).toLowerCase(Locale.ROOT).contains(q)
                    || zhEn("工作区", "work area").toLowerCase(Locale.ROOT).contains(q);
        }
        if (e.line() != null) {
            ProductionLine pl = e.line();
            return pl.name.toLowerCase(Locale.ROOT).contains(q)
                    || LiquidCommanderPages.formatLineModeLabel(pl.mode).toLowerCase(Locale.ROOT).contains(q)
                    || (pl.region != null && StorageListRow.bounds(pl.region).toLowerCase(Locale.ROOT).contains(q))
                    || (pl.machinePos != null && pl.machinePos.toString().contains(q));
        }
        if (e.mark() != null) {
            return markLabel(e.mark()).toLowerCase(Locale.ROOT).contains(q)
                    || e.mark().coordinates().toLowerCase(Locale.ROOT).contains(q);
        }
        return false;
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
        if (area.enabled()) {
            ui.icon(end - 112, ry + 7, 30, Icon.CHECK, "ghost",
                    zhEn("区内设备加入白名单", "Allow devices in this area"), mx, my,
                    inThisWorld(() -> offerAreaWhitelist(area)));
        }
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

    private void drawProductionLineRow(ProductionLine pl, int ry) {
        int delX = x + w - 42;
        int togX = delX - 34;
        int redrawX = togX - 34;
        int rebindX = redrawX - 34;
        boolean passive = pl.mode == ProductionLine.Mode.PASSIVE;
        boolean machineIo = pl.mode == ProductionLine.Mode.SINGLE_MACHINE_PROXY;
        boolean needsOutput = passive && pl.outputPorts.isEmpty() && pl.passiveOutputs.isEmpty();
        int textMaxW = Math.max(40, rebindX - x - 20 - (needsOutput ? 34 : 0));

        String modeLabel = LiquidCommanderPages.formatLineModeLabel(pl.mode);
        String detail;
        if (machineIo) {
            detail = formatExternalIoBrief(pl);
        } else if (needsOutput) {
            detail = zhEn("待绑定输出箱和产物", "Bind chest and product");
        } else if (passive && !pl.passiveOutputs.isEmpty() && !pl.outputPorts.isEmpty()) {
            detail = pl.passiveOutputs.get(0).displayName + " @" + pl.outputPorts.get(0).pos;
        } else if (pl.region != null) {
            detail = StorageListRow.bounds(pl.region);
        } else {
            detail = zhEn("未划区", "No region");
        }
        String title = pl.name + "  ·  " + modeLabel + (pl.enabled ? "" : zhEn("（已暂停）", " (Paused)"));
        textRow(title, detail, ry, textMaxW, pl.enabled ? palette.ink : palette.muted);
        if (hover(x, ry, textMaxW + 14, 44)) {
            ui.deferTooltip(pl.name + " · " + modeLabel, pl.region != null ? StorageListRow.bounds(pl.region) : detail, mx, my);
        }

        if (needsOutput) {
            ui.icon(rebindX - 34, ry + 7, 30, Icon.PLUS, "on",
                    zhEn("手持产物对准区内独立输出箱，打开此页后点击绑定",
                            "Hold a product, aim at a chest in the line, open this page and click"),
                    mx, my, inThisWorld(() -> changed(lineApi.bindPassiveOutput(pl).message)));
        }
        ui.icon(rebindX, ry + 7, 30, Icon.TARGET, "text",
                machineIo ? zhEn("点选重绑外置 IO", "Rebind External IO")
                        : zhEn("点选重划区域", "Pick new corners"), mx, my, inThisWorld(() -> {
                    if (machineIo) {
                        startUnifiedBinding.accept(UnifiedBindDraft.rebindExternalIo(pl));
                    } else {
                        RegionDrawDraft.beginProductionLine(pl.id, pl.name, pl.mode);
                        startBinding.run();
                    }
                }));
        ui.icon(redrawX, ry + 7, 30, Icon.CUBE_3D, "text",
                machineIo ? zhEn("3D 中重绑外置 IO", "Rebind IO in 3D")
                        : zhEn("3D 中重划区域", "Redraw in 3D"), mx, my, inThisWorld(() -> {
                    RegionDrawDraft.beginProductionLine(pl.id, pl.name, pl.mode);
                    enterBuilder.run();
                }));
        ui.icon(togX, ry + 7, 30, pl.enabled ? Icon.PAUSE : Icon.PLAY, "text",
                pl.enabled ? zhEn("暂停", "Pause") : zhEn("启用", "Enable"), mx, my,
                inThisWorld(() -> changed(lineApi.setLineEnabled(pl.id, !pl.enabled).message)));
        ui.icon(delX, ry + 7, 30, Icon.TRASH, "text", zhEn("删除", "Delete"), mx, my,
                () -> confirm(zhEn("删除 · ", "Delete · ") + pl.name, () -> {
                    lineApi.removeLine(pl.id);
                    changed(zhEn("已删除 · ", "Deleted · ") + pl.name);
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

    private void offerAreaWhitelist(WorkArea area) {
        List<WorldStation> snapshot = stations.stream().map(StationRow::station).toList();
        int count = rules.whitelistArea(area, snapshot, false);
        if (count == 0) {
            changed(zhEn("没有可新增的设备。可先重扫或检查保护规则。", "No new devices. Rescan or check protections."));
            return;
        }
        popup(area.region().label, List.of(
                action(zhEn("加入白名单 · " + count + " 个位置", "Allow " + count + " locations"), () -> {
                    int added = rules.whitelistArea(area, snapshot, true);
                    changed(zhEn("已加入白名单 · " + added + " 个位置", "Allowed " + added + " locations"));
                }),
                LiquidWidgets.MenuOption.item(zhEn("保留黑名单、保护和存取方向", "Keeps blocks, protection and transfer limits"), false, null),
                action(zhEn("取消", "Cancel"), () -> {})));
    }

    private void scopeHelp() {
        ui.deferTooltip(zhEn("同类区域合并生效，停用全部后恢复原范围。", "Areas combine. Disable all to restore range."),
                zhEn("黑名单和产线保护始终有效。", "Blocked and protected blocks stay excluded."), mx, my);
    }

    private void editArea(WorkArea area, AreaScope next, boolean enabled) {
        boolean updated = rules.updateWorkArea(area, next, enabled);
        changed(updated ? zhEn("工作区已更新", "Area updated")
                : zhEn("区域重复或已变化，请重新选择", "Area already exists or has changed"));
    }

    void areaSaved() {
        name.value = cornerA.value = cornerB.value = search.value = "";
        editing = coordinates = false;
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

    private void clearMenu() {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            String label = zhEn("清空", "Clear ") + kind.title() + (kind == Kind.PASSIVE ? zhEn("区域", " areas") : "");
            options.add(LiquidWidgets.MenuOption.item(label, false, () -> confirm(label, () -> {
                switch (kind) {
                    case MACHINE_ALLOW -> rules.clearMachineMarks(MachineRule.WHITELIST);
                    case MACHINE_DENY -> rules.clearMachineMarks(MachineRule.BLACKLIST);
                    case WHITELIST -> storage.clearWhitelist();
                    case BLACKLIST -> storage.clearBlacklist();
                    case PASSIVE -> storage.clearPassiveRegions();
                }
                changed(zhEn("已清除指定名单", "Rules cleared"));
            })));
        }
        if (rules.disposalTank() != null) {
            options.add(action(zhEn("解除废液罐绑定 ", "Unbind waste tank ") + rules.disposalTank(), inThisWorld(() -> {
                rules.setDisposalTank(null);
                changed(zhEn("已解除绑定", "Tank unbound"));
            })));
        }
        popup(zhEn("选择要清除的名单", "Choose rules to clear"), options);
    }

    private void setFilter(int next) {
        filter = next;
        ui.setScrollOffset("wa_rows", 0);
    }

    // =========================================================================
    //  机器 & 仓储站点列表
    // =========================================================================

    private int stationPolicy(boolean boxes, int width) {
        int top = y + 40;
        boolean showHelp = hover(x, y, width, 32);
        if (boxes) {
            StorageFilterMode mode = rules.getFilterMode();
            String[] choices = {zhEn("黑名单", "Deny list"), zhEn("白名单", "Allow list"), zhEn("混合模式", "Hybrid")};
            ui.drawDropdown("wa_storage_mode", x, y, width, 32, choices[mode.ordinal()], choices,
                    mode.ordinal(), mx, my, i -> storage.setFilterMode(StorageFilterMode.values()[i]));
            int radius = rules.getStorageScanRadius();
            sub.draw(zhEn("半径 ", "Radius ") + radius, x + 6, top + 8, palette.muted);
            ui.drawSlider("wa_radius", x + 84, top + 7, w - 128, 4, 256, radius, v -> {
                int value = (int) Math.round(v);
                if (rules.getStorageScanRadius() != value) storage.setHorizontalRadius(value);
            });
            ui.icon(x + w - 32, top, 32, Icon.SETTINGS, "text", zhEn("仓储范围与无线终端", "Storage range and wireless"),
                    mx, my, this::storageMenu);
            top += 38;
            boolean covered = mode == StorageFilterMode.HYBRID && !rules.isHybridIncludeInRange() && rules.isWhitelistCovered();
            if (showHelp) ui.deferTooltip(switch (mode) {
                case BLACKLIST -> zhEn("允许附近的容器，跳过黑名单。", "Use nearby containers except blocked ones.");
                case WHITELIST -> rules.isWhitelistRespectsRange()
                        ? zhEn("只用半径内的白名单容器。", "Only nearby allowed containers.")
                        : zhEn("只用白名单容器，不限距离。", "Allow list only, regardless of range.");
                case HYBRID -> rules.isHybridIncludeInRange()
                        ? zhEn("使用附近容器和远处白名单，跳过黑名单。", "Use nearby and allowed containers.")
                        : zhEn("有白名单时只用白名单，否则按半径。", "Use allow list if present, else radius.");
            }, zhEn("有仓储工作区时，容器也须在区内。", "Active storage areas still apply."), mx, my);
            if (covered) {
                hint(zhEn("没有可用的白名单记录，请添加或清空名单。", "No active entries. Add entries or clear the allow list."), top, true);
                top += 22;
            }
        } else {
            MachineMode mode = rules.getMachineMode();
            String[] labels = {zhEn("跟随仓储", "Use storage"), zhEn("黑名单", "Deny list"), zhEn("白名单", "Allow list")};
            ui.drawDropdown("wa_policy", x, y, width, 32, labels[mode.ordinal()], labels,
                    mode.ordinal(), mx, my, i -> rules.setMachineMode(MachineMode.values()[i]));
            if (showHelp) ui.deferTooltip(switch (mode) {
                case LINKED -> zhEn("沿用仓储名单，也可单独标记机器。", "Use storage rules and machine marks.");
                case BLACKLIST -> zhEn("跳过黑名单内的机器。", "Skip machines on the deny list.");
                case WHITELIST -> zhEn("多方块只需加白主机，仓室须在区内。", "Allow controllers. Keep ports in the area.");
            }, zhEn("黑名单和产线保护始终有效。", "Blocked and protected blocks stay excluded."), mx, my);
            if (mode == MachineMode.LINKED) {
                int buttonW = 112;
                String detail = zhEn("仓储名单也影响机器", "Storage rules also apply to machines");
                sub.draw(sub.trim(detail, Math.max(0, w - buttonW - 16)), x + 6, top + 5, palette.trmWarn());
                ui.drawIconTextButton(x + w - buttonW, top, buttonW, 26, null,
                        zhEn("独立白名单", "Separate"), "primary", mx, my, inThisWorld(() -> {
                            rules.useIndependentMachineWhitelist();
                            changed(zhEn("只用机器白名单，原仓储名单已保留", "Using machine allow list only. Storage rules kept."));
                        }), null);
                if (hover(x + w - buttonW, top, buttonW, 26)) {
                    ui.deferTooltip(zhEn("只允许机器白名单中的主机", "Only listed controllers will run"),
                            zhEn("不复制仓储标记。可随时切回跟随仓储。", "No marks copied. You can switch back anytime."), mx, my);
                }
                top += 32;
            }
            if (mode == MachineMode.WHITELIST && !rules.hasMachineWhitelist()) {
                hint(zhEn("机器白名单为空，请先点选绑定或添加机器。", "Allow list empty. Bind or add a machine."), top, true);
                top += 22;
            }
        }
        return top;
    }

    private boolean portEditor;
    private BlockPos3 controller;
    private GtMachineInspector.Controller choices;
    private final Map<BlockPos3, MultiblockBinding.Port> selectedPorts = new java.util.LinkedHashMap<>();
    private final List<BlockPos3> portRows = new ArrayList<>();
    private Map<BlockPos3, String> controllers;

    private void openPorts(BlockPos3 pos) {
        switchTo(Tab.MACHINES);
        portEditor = true;
        controller = pos;
        portRows.clear();
        selectedPorts.clear();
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
        MultiblockBinding saved = rules.binding(pos);
        if (saved != null) selectedPorts.putAll(saved.ports());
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
            value = new MultiblockBinding(live.id(), selectedPorts);
        }
        if (!rules.setBinding(controller, value)) {
            changed(zhEn("仓室受保护或已被占用", "Protected or occupied port"));
            return;
        }
        StationRegistry.get().refreshController(mc.theWorld, controller, RtsUiApi.world().getPlayerFeet());
        ClientWarmupManager.get().requestStationScan(mc);
        changed(clear ? zhEn("已恢复自动识别", "Automatic detection restored") : zhEn("仓室已绑定", "Ports bound"));
        openPorts(null);
    }

    private void drawPorts() {
        ui.icon(x, y, 32, Icon.CHEVRON_LEFT, "text", zhEn("返回", "Back"), mx, my, () -> {
            if (controller == null) switchTo(Tab.MACHINES);
            else openPorts(null);
        });
        boolean picking = controller == null;
        String title = picking ? zhEn("多方块列表（右键查看/解绑）", "Multiblock list")
                : (choices == null ? zhEn("未加载", "Unavailable") : choices.name()) + " " + controller
                        + zhEn(" · 已选 ", " · Selected ") + selectedPorts.size();
        bold.draw(bold.trim(title, Math.max(0, w - (picking ? 40 : 120))), x + 38, y + 7, palette.ink);
        if (!picking) {
            if (rules.binding(controller) != null)
                ui.icon(x + w - 70, y, 32, Icon.TRASH, "text", zhEn("恢复自动识别", "Restore auto"), mx, my,
                        () -> confirm(zhEn("解除当前绑定？", "Remove binding?"), () -> savePorts(true)));
            ui.icon(x + w - 32, y, 32, Icon.SAVE, "primary", zhEn("保存绑定", "Save ports"), mx, my,
                    inThisWorld(() -> savePorts(false)));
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
                boolean missing = choices == null || !choices.ports().containsKey(pos);
                if (missing || (checked && !port.equals(selectedPorts.get(pos)))) label += zhEn(" · 已失效", " · Invalid");
                int others = rules.otherBindingCount(controller, pos);
                if (!missing && others > 0) label += checked
                        ? zhEn(" · 共用 ×", " · Shared ×") + (others + 1)
                        : zhEn(" · 可共用，已绑定 ", " · Shareable, bound ×") + others;
                click = () -> {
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

    private void drawStations(boolean boxes) {
        int modeWidth = w < 330 ? 108 : 128;
        int top = stationPolicy(boxes, modeWidth);
        int searchX = x + modeWidth + 8;
        ui.drawTextInputWithIcon(search, searchX, y, x + w - 40 - searchX, 32, Icon.SEARCH);
        String[] labels = {zhEn("全部", "All"), zhEn("可用", "Usable"), zhEn("受限", "Blocked"),
                zhEn("白名单", "Allowed"), zhEn("黑名单", "Denied")};
        ui.icon(x + w - 32, y, 32, Icon.FILTER, filter == 0 ? "ghost" : "on",
                zhEn("筛选 · ", "Filter · ") + labels[filter], mx, my, () -> {
                    List<LiquidWidgets.MenuOption> options = new ArrayList<>();
                    for (int i = 0; i < labels.length; i++) {
                        int selected = i;
                        options.add(LiquidWidgets.MenuOption.item(labels[i], filter == i, inThisWorld(() -> setFilter(selected))));
                    }
                    popup(zhEn("筛选", "Filter"), options);
                });
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        String key = tab + "/" + filter + "/" + q;
        if (!key.equals(lastFilter)) {
            if (lastFilter != null) ui.setScrollOffset("wa_rows", 0);
            lastFilter = key;
            visible = stations.stream().filter(row -> (row.station.type == StationType.STORAGE) == boxes
                    && row.text.contains(q) && switch (filter) {
                        case 1 -> row.available();
                        case 2 -> !row.available();
                        case 3 -> mark(row.station.pos, boxes) == MachineRule.WHITELIST;
                        case 4 -> mark(row.station.pos, boxes) == MachineRule.BLACKLIST;
                        default -> true;
                    }).toList();
        }
        list(top, visible.size(), zhEn("未找到匹配项，可更换筛选或重扫站点。", "No matches. Change filters or rescan."),
                (index, ry) -> drawStation(visible.get(index), ry, boxes));
    }

    private MachineRule mark(BlockPos3 pos, boolean box) {
        if (!box) return rules.machineRule(pos);
        if (rules.isInStorageBlacklist(pos)) return MachineRule.BLACKLIST;
        if (rules.isInStorageWhitelist(pos)) return MachineRule.WHITELIST;
        return MachineRule.DEFAULT;
    }

    private void drawStation(StationRow row, int ry, boolean box) {
        WorldStation station = row.station;
        String status = accessLabel(row);
        String exception = !row.available() || row.fetch != row.deposit ? status : switch (mark(station.pos, box)) {
            case DEFAULT -> "";
            case WHITELIST -> zhEn("白名单", "Allowed");
            case BLACKLIST -> zhEn("黑名单", "Denied");
        };
        int menuX = x + w - 44;
        int quickX = menuX - 34;
        int statusX = quickX - 8 - (int) Math.ceil(sub.width(exception));
        String detail = station.pos.toString();
        if (!box) {
            if (station.type == StationType.GT_MULTIBLOCK && rules.binding(station.pos) != null) {
                detail += zhEn(" · 手动多方块", " · Manual ports");
            }
            ProductionLine proxy = proxyByMachine.get(station.pos);
            if (proxy != null) {
                detail += " · " + formatExternalIoBrief(proxy);
            }
        } else {
            String owner = ioPortOwner.get(station.pos);
            if (owner != null) detail += " · " + owner;
        }
        textRow(station.displayName, detail, ry, statusX - x - 22, palette.ink);
        if (!exception.isEmpty()) sub.draw(exception, statusX, ry + 14, row.available() ? palette.muted : palette.trmWarn());
        Runnable open = () -> stationMenu(row);
        ui.addHit(x, ry, quickX - x, 44, open, open);
        MachineRule current = mark(station.pos, box);
        boolean allowed = current == MachineRule.WHITELIST;
        if (current == MachineRule.BLACKLIST) {
            ui.icon(quickX, ry + 7, 30, Icon.BAN, "text", zhEn("查看黑名单规则", "Review blocked device"), mx, my, open);
        } else {
            ui.icon(quickX, ry + 7, 30, allowed ? Icon.CHECK : Icon.PLUS, allowed ? "on" : "ghost",
                    allowed ? zhEn("移出白名单", "Remove from allow list") : zhEn("加入白名单", "Add to allow list"),
                    mx, my, inThisWorld(() -> {
                        if (mark(station.pos, box) == current) {
                            markPosition(station.pos, box, allowed ? MachineRule.DEFAULT : MachineRule.WHITELIST);
                        }
                    }));
        }
        if (hover(x, ry, quickX - x, 44)) {
            ui.deferTooltip(station.displayName + " · " + status,
                    LiquidCommanderScreen.formatStationType(station.type) + "  " + detail, mx, my);
        }
        ui.icon(menuX, ry + 7, 30, Icon.MORE, "text",
                box ? zhEn("名单与存取", "Rules and transfers") : zhEn("机器操作", "Machine actions"), mx, my, open);
    }

    private static String formatExternalIoBrief(ProductionLine pl) {
        int inN = pl.inputPorts.size();
        int outN = pl.outputPorts.size();
        String inText = inN > 0 ? zhEn("进×", "In×") + inN : zhEn("直进", "Direct-in");
        String outText = outN > 0 ? zhEn("出×", "Out×") + outN : zhEn("直出", "Direct-out");
        return (pl.enabled ? zhEn("外置IO ", "ExtIO ") : zhEn("外置IO(停) ", "ExtIO(off) ")) + inText + "/" + outText;
    }

    private String accessLabel(StationRow row) {
        return switch (row.reason) {
            case OUTSIDE_AREA -> zhEn("区外", "Outside");
            case MACHINE_DENIED, STORAGE_DENIED -> zhEn("已禁用", "Denied");
            case PROTECTED -> zhEn("受保护", "Protected");
            case LINE -> zhEn("产线专用", "Reserved");
            case NOT_LISTED -> zhEn("不在白名单", "Unlisted");
            case OUT_OF_RANGE -> zhEn("超范围", "Too far");
            case ATTACHMENT -> zhEn("附属受限", "Port blocked");
            case TRANSFER_DISABLED -> zhEn("禁存取", "Disabled");
            case WIRELESS_DISABLED -> zhEn("无线关闭", "Offline");
            case UNKNOWN -> zhEn("待确认", "Unknown");
            case ALLOWED -> row.fetch != row.deposit
                    ? (row.fetch ? zhEn("只取", "Take") : zhEn("只存", "Put")) : zhEn("可用", "Usable");
        };
    }

    private void markPosition(BlockPos3 pos, boolean box, MachineRule mark) {
        if (mark(pos, box) == mark) return;
        if (box) {
            switch (mark) {
                case DEFAULT -> storage.clearStorageBlock(pos);
                case WHITELIST -> storage.addWhitelistBlock(pos);
                case BLACKLIST -> storage.addBlacklistBlock(pos);
            }
        } else {
            rules.setMachineRule(pos, mark);
        }
        changed(zhEn("已更新 ", "Updated ") + pos);
    }

    private void storageMenu() {
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        options.add(toggle(zhEn("白名单也受半径限制", "Apply radius to allowed containers"),
                rules.isWhitelistRespectsRange(), storage::setWhitelistRespectsRange));
        options.add(toggle(zhEn("混合模式包含范围内的容器", "Include nearby containers in hybrid mode"),
                rules.isHybridIncludeInRange(), storage::setHybridIncludeInRange));
        options.add(toggle(zhEn("白名单模式允许 AE2 无线终端", "Allow AE2 wireless in allow-list mode"),
                rules.isAllowAe2WirelessInWhitelistMode(), storage::setAllowAe2InWhitelistMode));
        for (int range : new int[]{0, 4, 8, 16, 32, 64, 128}) {
            String label = range == 0 ? zhEn("按球形半径", "Spherical range") : zhEn("上下各 ", "Vertical ±") + range;
            options.add(LiquidWidgets.MenuOption.item(label, rules.getStorageScanVerticalRadius() == range,
                    inThisWorld(() -> storage.setVerticalRadius(range))));
        }
        popup(zhEn("仓储范围和无线终端", "Storage range & wireless"), options);
    }

    private LiquidWidgets.MenuOption toggle(String label, boolean on, Consumer<Boolean> setter) {
        return LiquidWidgets.MenuOption.item(label, on, inThisWorld(() -> setter.accept(!on)));
    }

    private void stationMenu(StationRow row) {
        WorldStation st = row.station;
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        options.add(LiquidWidgets.MenuOption.item(accessLabel(row) + " · " + st.pos, false, null));
        boolean box = st.type == StationType.STORAGE;
        if (st.type == StationType.GT_MULTIBLOCK) {
            options.add(action(zhEn("世界点选绑定仓室", "Pick ports in world"), () ->
                    startUnifiedBinding.accept(UnifiedBindDraft.multiblockForController(Minecraft.getMinecraft().theWorld, st.pos))));
            options.add(action(zhEn("列表编辑仓室", "Edit ports in list"), () -> openPorts(st.pos)));
        }
        if (!box && st.type != StationType.WATER_SOURCE) {
            ProductionLine proxy = proxyByMachine.get(st.pos);
            if (proxy == null) {
                options.add(action(zhEn("点选绑定外置 IO（进/出料口）", "Bind External IO ports"), () ->
                        startUnifiedBinding.accept(UnifiedBindDraft.externalIoForMachine(st.pos, st.displayName))));
            } else {
                options.add(action(zhEn("重绑外置 IO", "Rebind External IO"), () ->
                        startUnifiedBinding.accept(UnifiedBindDraft.rebindExternalIo(proxy))));
                options.add(action(proxy.enabled ? zhEn("暂停外置 IO", "Pause External IO") : zhEn("启用外置 IO", "Enable External IO"),
                        () -> changed(lineApi.setLineEnabled(proxy.id, !proxy.enabled).message)));
                options.add(new LiquidWidgets.MenuOption(zhEn("解除外置 IO", "Remove External IO"), "", Icon.TRASH,
                        false, false, true, inThisWorld(() -> {
                    lineApi.removeLine(proxy.id);
                    changed(zhEn("已解除外置 IO", "External IO removed"));
                })));
            }
        }
        markActions(options, st.pos, box, "");
        if (box) {
            boolean bound = st.pos.equals(rules.disposalTank());
            if (bound || com.gtnhrts.compat.UnifiedStorageBridge.isDisposalTank(Minecraft.getMinecraft().theWorld, st.pos)) {
                options.add(action(bound ? zhEn("解除废液罐绑定", "Unbind waste tank")
                        : zhEn("设为专用废液罐", "Use as waste tank"), inThisWorld(() -> {
                    rules.setDisposalTank(bound ? null : st.pos);
                    changed(bound ? zhEn("已解除绑定", "Tank unbound")
                            : zhEn("废液将送至此罐，停止常规存取", "Reserved for waste fluids"));
                })));
            }
            TransferMode active = rules.transferMode(st.pos);
            for (TransferMode mode : TransferMode.values()) {
                String text = switch (mode) {
                    case DEFAULT -> zhEn("可取可存", "Take and store");
                    case FETCH_ONLY -> zhEn("只取", "Take only");
                    case DEPOSIT_ONLY -> zhEn("只存", "Store only");
                    case DISABLED -> zhEn("禁止存取", "Disable transfers");
                };
                options.add(new LiquidWidgets.MenuOption(text, "", null, mode == active,
                        mode == TransferMode.DEFAULT, false, inThisWorld(() -> {
                            storage.setTransferMode(st.pos, mode);
                            refreshAt = 0;
                        })));
            }
        }
        protectionAction(options, st.pos);
        options.add(action(zhEn("前往此处", "Walk here"),
                () -> toast.accept(RtsUiApi.crafting().walkToStation(st.pos).message)));
        if (!box && st.type != StationType.WATER_SOURCE && row.available()) {
            options.add(action(zhEn("清理机器", "Clean machine"),
                    () -> toast.accept(RtsUiApi.crafting().cleanupMachine(st.pos).message)));
        }
        for (WorkArea area : areas) {
            if (area.enabled() && area.region().contains(st.pos)) options.add(LiquidWidgets.MenuOption.item(
                    area.region().label + " · " + scopes()[area.scope().ordinal()], false, null));
        }
        popup(st.displayName, options);
    }

    private void targetMenu() {
        BlockPos3 pos = RtsUiApi.world().getLookedBlockPos();
        if (pos == null) {
            toast.accept(zhEn("请先对准一个方块，也可以直接在机器或仓储列表设置。", "Aim at a block or edit it in the station list."));
            return;
        }
        List<LiquidWidgets.MenuOption> options = new ArrayList<>();
        for (StationRow row : stations) {
            if (pos.equals(row.station.pos)) {
                options.add(LiquidWidgets.MenuOption.item(row.station.displayName + " · " + accessLabel(row), false, null));
                break;
            }
        }
        if (rules.binding(pos) != null || GtMachineInspector.portChoices(Minecraft.getMinecraft().theWorld, pos) != null) {
            options.add(action(zhEn("世界点选绑定仓室", "Pick ports in world"), () ->
                    startUnifiedBinding.accept(UnifiedBindDraft.multiblockForController(Minecraft.getMinecraft().theWorld, pos))));
            options.add(action(zhEn("列表编辑仓室", "Edit ports in list"), () -> openPorts(pos)));
        }
        markActions(options, pos, false, zhEn("机器 · ", "Machine · "));
        markActions(options, pos, true, zhEn("仓储 · ", "Storage · "));
        protectionAction(options, pos);
        popup(zhEn("准星方块 ", "Target ") + pos, options);
    }

    private void markActions(List<LiquidWidgets.MenuOption> options, BlockPos3 pos, boolean box, String prefix) {
        MachineRule current = mark(pos, box);
        for (MachineRule value : MachineRule.values()) {
            String label = switch (value) {
                case DEFAULT -> zhEn("默认", "Default");
                case WHITELIST -> zhEn("白名单", "Allow list");
                case BLACKLIST -> zhEn("黑名单", "Deny list");
            };
            options.add(new LiquidWidgets.MenuOption(prefix + label, "", null, value == current,
                    value == MachineRule.DEFAULT, false, inThisWorld(() -> markPosition(pos, box, value))));
        }
    }

    private void protectionAction(List<LiquidWidgets.MenuOption> options, BlockPos3 pos) {
        boolean passive = storage.getPassiveBlockedBlocks().contains(pos);
        String label = passive ? zhEn("移除单格保护", "Unprotect block") : zhEn("保护此方块", "Protect block");
        options.add(LiquidWidgets.MenuOption.action(label, passive ? Icon.UNLOCK : Icon.LOCK, true, inThisWorld(() -> {
            if (passive) storage.removePassiveBlock(pos);
            else storage.addPassiveBlock(pos);
            changed(zhEn("已更新单格保护 ", "Protection updated ") + pos);
        })));
    }
}
