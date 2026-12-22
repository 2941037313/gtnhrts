package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.RegionDrawDraft;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.api.ui.StorageUiApi;
import com.gtnhrts.client.lifecycle.ClientWarmupManager;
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
import java.util.Map;
import java.util.Locale;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 工作区限定在哪儿操作，名单限定用哪些方块，箱子的取放方向单独设置。 */
final class WorkAreaPage {
    enum Tab { AREAS, MACHINES, STORAGE, MARKS }
    private final LiquidWidgets ui;
    private final Consumer<String> toast;
    private final Runnable enterBuilder;
    private final Runnable startBinding;
    private final StorageAccessConfig rules = StorageAccessConfig.get();
    private final StorageUiApi storage = StorageUiApi.get();
    private Tab tab = Tab.AREAS;
    private AreaScope scope = AreaScope.MACHINES;
    private boolean editing, coordinates;
    private Kind markKind = Kind.MACHINE_ALLOW;
    private int filter;
    private StorageListRow renaming;
    private LiquidWidgets.TextInput rename;
    private final Map<BlockPos3, String> stationNames = new HashMap<>();
    private LiquidWidgets.TextInput name, cornerA, cornerB, search;
    private List<WorkArea> areas = List.of();
    private List<StorageListRow> marks = List.of();
    private List<String> areaCounts = List.of();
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

    WorkAreaPage(LiquidWidgets ui, Consumer<String> toast, Runnable enterBuilder, Runnable startBinding) {
        this.ui = ui;
        this.toast = toast;
        this.enterBuilder = enterBuilder;
        this.startBinding = startBinding;
    }

    void registerInputs() {
        name = ui.registerInput("wa_name", "", zhEn("区域名称（可选）", "Area name (optional)"), 36);
        cornerA = ui.registerInput("wa_a", "", zhEn("角点 A  x,y,z", "Corner A  x,y,z"), 38);
        cornerB = ui.registerInput("wa_b", "", zhEn("角点 B  x,y,z", "Corner B  x,y,z"), 38);
        cornerA.imeEnabled = cornerB.imeEnabled = false;
        rename = ui.registerInput("wa_rename", "", zhEn("名单名称", "Rule name"), 36);
        rename.onEnter = this::saveRename;
        search = ui.registerInput("wa_search", "", zhEn("名称、类型或坐标", "Name, type or position"), 60);
    }

    void open(String target) {
        switchTo(switch (target) {
            case "stations", "machines" -> Tab.MACHINES;
            case "storage", "filter" -> Tab.STORAGE;
            case "lists", "diag" -> Tab.MARKS;
            default -> Tab.AREAS;
        });
    }

    void locate(WorldStation station) {
        switchTo(station.type == StationType.STORAGE ? Tab.STORAGE : Tab.MACHINES);
        search.value = station.pos.toString();
    }

    Tab selectedTab() { return tab; }

    void switchTo(Tab target) {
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
        if (worldId != null && !worldId.equals(rules.worldId())) {
            ui.closePopup();
            name.value = cornerA.value = cornerB.value = search.value = "";
            switchTo(Tab.AREAS);
        }
        worldId = rules.worldId();
        scanning = busy;
        refreshAt = now + 850;
        areas = rules.getWorkAreas();
        marks = StorageListRow.all(storage, rules);
        // 让新框的区域排在大量历史单点之前，避免返回时看不到刚保存的范围。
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
        // 编辑区域时显示框内发现的实际方块数，包含已禁用设备，不把可用率和框选结果混为一谈。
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
        heading.draw(title, x, top + 3, palette.ink);
        int right = x + w;
        if (tab == Tab.MACHINES) {
            int widthPorts = w >= 360 ? 114 : 32;
            right -= widthPorts + 6;
            Runnable open = inThisWorld(() -> openPorts(null));
            String label = zhEn("绑定多方块", "Bind ports");
            if (widthPorts == 32) ui.icon(right + 6, top, 32, Icon.PIN, "primary", label, mx, my, open);
            else ui.drawIconTextButton(right + 6, top, widthPorts, 32, Icon.PIN, label, "primary", mx, my, open, null);
        }
        if (tab == Tab.AREAS) {
            right -= 38;
            String add = zhEn("新建工作区", "Add work area");
            ui.icon(right + 6, top, 32, editing ? Icon.CLOSE : Icon.PLUS, editing ? "on" : "primary",
                    editing ? zhEn("收起编辑栏", "Close editor") : add, mx, my, () -> editing = !editing);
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
            if (tab == Tab.MARKS) RegionDrawDraft.beginStorageRegion(markKind.target, name.value);
            else RegionDrawDraft.beginWorkArea(name.value, switch (tab) {
                case MACHINES -> AreaScope.MACHINES;
                case STORAGE -> AreaScope.STORAGE;
                default -> scope;
            });
            startBinding.run();
        });
        if (ui.drawIconTextButton(bindX, top, bindWidth, 32, Icon.TARGET,
                bindWidth == 32 ? "" : zhEn("点选绑定", "Bind blocks"), "ghost", mx, my, bind, this::targetMenu)) {
            ui.deferTooltip(pointHint(tab != Tab.MARKS), zhEn("右键设置准星方块", "Right-click to edit the targeted block"), mx, my);
        }
        ui.icon(right - 32, top, 32, Icon.REFRESH, scanning ? "on" : "text",
                scanning ? zhEn("正在扫描", "Scanning") : zhEn("重新扫描机器和容器", "Rescan machines and storage"),
                mx, my, () -> {
                    if (!scanning) ClientWarmupManager.get().requestStationScan(Minecraft.getMinecraft());
                    refreshAt = 0;
                });
        String[] tabs = {zhEn("区域", "Areas"), zhEn("机器", "Machines"), zhEn("仓储", "Storage"),
                zhEn("名单与保护", "Rules")};
        ui.drawTabs("work_tabs", x, top + 36, w, 32, tabs, tab.ordinal(), mx, my, i -> switchTo(Tab.values()[i]));
        switch (tab) {
            case AREAS -> drawAreas();
            case MACHINES -> {
                if (portEditor) drawPorts();
                else drawStations(false);
            }
            case STORAGE -> drawStations(true);
            case MARKS -> drawMarks();
        }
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
            if (openedIn.equals(rules.worldId())) task.run();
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
        // 同一张玻璃面板承载列表，只有悬停的行需要额外底色。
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

    private String[] kinds() {
        return java.util.Arrays.stream(Kind.values()).map(Kind::title).toArray(String[]::new);
    }

    private void drawAreas() {
        int top = editor(true);
        String empty = editing ? zhEn("选择用途后点选绑定、3D 框选或输入坐标。", "Choose a scope, then pick blocks, draw in 3D or enter coordinates.")
                : zhEn("还没有工作区。点右上角的 + 划定范围。", "Use + to define your first work area.");
        list(top, areas.size(), empty, (i, ry) -> {
            WorkArea area = areas.get(i);
            int end = x + w - 14;
            int scopeWidth = w < 330 ? 86 : 104;
            int scopeX = end - 120 - scopeWidth;
            String title = area.region().label;
            String detail = areaCounts.get(i);
            String bounds = StorageListRow.bounds(area.region());
            int width = scopeX - x - 18;
            if (sub.width(detail + "    " + bounds) <= width) detail += "    " + bounds;
            textRow(title, detail, ry, width, area.enabled() ? palette.ink : palette.muted);
            if (hover(x, ry, scopeX - x, 44)) ui.deferTooltip(title, bounds, mx, my);

            String[] labels = scopes();
            ui.drawDropdown("wa_scope_" + i, scopeX, ry + 7, scopeWidth, 30,
                    labels[area.scope().ordinal()], labels, area.scope().ordinal(), mx, my,
                    index -> editArea(area, AreaScope.values()[index], area.enabled()));
            if (hover(scopeX, ry + 7, scopeWidth, 30)) scopeHelp(true);
            if (area.enabled()) {
                ui.icon(end - 112, ry + 7, 30, Icon.CHECK, "ghost",
                        zhEn("区内设备加入白名单", "Allow devices in this area"), mx, my,
                        inThisWorld(() -> offerAreaWhitelist(area)));
            }
            ui.drawSwitch("wa_enabled_" + i, end - 76, ry + 12, area.enabled(),
                    () -> editArea(area, area.scope(), !area.enabled()));
            if (hover(end - 80, ry + 8, 44, 28)) ui.deferTooltip(area.enabled()
                    ? zhEn("停用工作区", "Disable area") : zhEn("启用工作区", "Enable area"), mx, my);
            ui.icon(end - 30, ry + 7, 30, Icon.TRASH, "text", zhEn("删除工作区", "Delete area"), mx, my,
                    () -> confirm(zhEn("删除工作区 · ", "Delete area · ") + title, () -> {
                        if (rules.removeWorkArea(area)) changed(zhEn("工作区已删除", "Area removed"));
                        else changed(zhEn("工作区已变化，请重新选择", "Area changed. Select it again."));
                    }));
        });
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

    private void scopeHelp(boolean area) {
        if (area) {
            ui.deferTooltip(zhEn("同类区域合并生效，停用全部后恢复原范围。", "Areas combine. Disable all to restore range."),
                    zhEn("黑名单和产线保护始终有效。", "Blocked and protected blocks stay excluded."), mx, my);
        } else if (markKind != Kind.PASSIVE) {
            ui.deferTooltip(zhEn("框内新增的设备也适用", "Includes devices placed later"),
                    zhEn("覆盖同类设备的相反名单，保留被动保护。", "Replaces opposite rules for this type. Protection stays active."), mx, my);
        } else {
            ui.deferTooltip(zhEn("被动保护会禁止使用区内机器和容器。", "Protection blocks machines and containers."),
                    zhEn("白名单不能解除保护。", "Allow lists cannot override protection."), mx, my);
        }
    }

    private void editArea(WorkArea area, AreaScope next, boolean enabled) {
        boolean updated = rules.updateWorkArea(area, next, enabled);
        changed(updated ? zhEn("工作区已更新", "Area updated")
                : zhEn("区域重复或已变化，请重新选择", "Area already exists or has changed"));
    }

    private static String pointHint(boolean area) {
        return area ? zhEn("点选绑定 · 左键选择两个对角", "Bind blocks · Click two opposite corners")
                : zhEn("点选绑定 · 左键选单格或两个对角", "Bind blocks · Click one block or two opposite corners");
    }

    /** 名单页常驻框选栏。框选与输入坐标共用同一份名称和用途。 */
    private int editor(boolean area) {
        if (area && !editing) return y;
        String[] choices = area ? scopes() : kinds();
        int selected = area ? scope.ordinal() : markKind.ordinal();
        int kindWidth = Math.min(area ? 104 : 132, w - 124);
        int end = x + w;
        ui.drawDropdown("wa_kind_" + area, x, y, kindWidth, 32, choices[selected], choices,
                selected, mx, my, index -> {
                    if (area) scope = AreaScope.values()[index];
                    else {
                        markKind = Kind.values()[index];
                        if (filter != 0) setFilter(markKind.category());
                    }
                });
        if (hover(x, y, kindWidth, 32)) scopeHelp(area);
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
        Runnable prepare = () -> {
            if (area) RegionDrawDraft.beginWorkArea(name.value, scope);
            else RegionDrawDraft.beginStorageRegion(markKind.target, name.value);
        };
        Runnable draw = inThisWorld(() -> { prepare.run(); enterBuilder.run(); });
        Runnable bind = inThisWorld(() -> { prepare.run(); startBinding.run(); });
        String pointHint = pointHint(area);
        if (drawWidth == 32) {
            ui.icon(bindX, y, 32, Icon.TARGET, "ghost", pointHint, mx, my, bind);
            ui.icon(drawX, y, 32, Icon.CUBE_3D, "primary", zhEn("在 3D 视图框选", "Draw in 3D"), mx, my, draw);
        } else {
            if (ui.drawIconTextButton(bindX, y, drawWidth, 32, Icon.TARGET, zhEn("点选绑定", "Bind blocks"),
                    "ghost", mx, my, bind, null)) ui.deferTooltip(pointHint, mx, my);
            ui.drawIconTextButton(drawX, y, drawWidth, 32, Icon.CUBE_3D, zhEn("3D 框选", "Draw in 3D"),
                    "primary", mx, my, draw, null);
        }
        int coordinateY = y + (stacked ? 80 : 40);
        if (!coordinates) return coordinateY;
        int cw = (w - 48) / 2;
        ui.drawTextInputWithIcon(cornerA, x, coordinateY, cw, 32, null);
        ui.drawTextInputWithIcon(cornerB, x + 8 + cw, coordinateY, cw, 32, null);
        ui.icon(end - 32, coordinateY, 32, Icon.SAVE, "primary", zhEn("保存区域", "Save area"), mx, my, inThisWorld(() -> {
            BlockPos3 a = LiquidCommanderPages.parsePos(cornerA.value, null);
            BlockPos3 b = LiquidCommanderPages.parsePos(cornerB.value, null);
            if (a == null || b == null) {
                toast.accept(zhEn("两个角点都需要填写 x,y,z", "Enter x,y,z for both corners"));
                return;
            }
            String label = name.value.isBlank() ? choices[selected] : name.value.trim();
            if (area) {
                if (!rules.addWorkArea(label, scope, a, b)) {
                    toast.accept(zhEn("这个工作区已经存在，请在列表里启用或修改", "This area exists. Edit it in the list."));
                    return;
                }
            } else {
                switch (markKind) {
                    case MACHINE_ALLOW -> rules.addMachineRegion(MachineRule.WHITELIST, label, a, b);
                    case MACHINE_DENY -> rules.addMachineRegion(MachineRule.BLACKLIST, label, a, b);
                    case WHITELIST -> storage.addWhitelistRegion(label, a, b);
                    case BLACKLIST -> storage.addBlacklistRegion(label, a, b);
                    case PASSIVE -> storage.addPassiveRegion(label, a, b);
                }
            }
            areaSaved();
            changed(zhEn("已保存 · ", "Saved · ") + label);
        }));
        return coordinateY + 40;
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

    private void drawMarks() {
        int top = editor(false);
        String[] labels = {zhEn("全部", "All"), zhEn("机器", "Machines"), zhEn("仓储", "Storage"),
                zhEn("被动保护", "Protected")};
        ui.drawDropdown("wa_mark_filter", x, top, 114, 32, labels[filter], labels, filter, mx, my, this::setFilter);
        ui.drawTextInputWithIcon(search, x + 122, top, w - 162, 32, Icon.SEARCH);
        ui.icon(x + w - 32, top, 32, Icon.TRASH, "text", zhEn("批量清除名单", "Clear rules"), mx, my, this::clearMenu);
        filterMarks();
        String empty = marks.isEmpty() ? zhEn("选择名单后点「点选绑定」或「3D 框选」。", "Choose a rule, then bind blocks or draw in 3D.")
                : zhEn("没有匹配的规则", "No matching rules");
        list(top + 40, filteredMarks.size(), empty, (i, ry) -> {
            StorageListRow row = filteredMarks.get(i);
            if (row.equals(renaming)) {
                ui.drawTextInputWithIcon(rename, x + 10, ry + 6, w - 94, 32, Icon.EDIT);
                ui.icon(x + w - 78, ry + 7, 30, Icon.CHECK, "primary", zhEn("保存名称", "Save name"),
                        mx, my, this::saveRename);
                ui.icon(x + w - 44, ry + 7, 30, Icon.CLOSE, "ghost", zhEn("取消", "Cancel"),
                        mx, my, () -> renaming = null);
                return;
            }
            String label = markLabel(row);
            textRow(label, row.coordinates(), ry, w - 96, palette.ink);
            if (hover(x, ry, w - 82, 44)) ui.deferTooltip(label, row.coordinates(), mx, my);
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
                    () -> confirm(label + " " + row.coordinates(), () -> changed(row.remove(storage).message)));
        });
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
        boolean ok = worldId.equals(rules.worldId()) && renaming.rename(rules, rename.value);
        renaming = null;
        ui.setFocusedInputId(null);
        changed(ok ? zhEn("名称已保存", "Name saved") : zhEn("名单已变化，请重新选择", "List changed. Select the entry again."));
    }

    private List<StorageListRow> filteredMarks = List.of();

    private void filterMarks() {
        String q = search.value.trim().toLowerCase(Locale.ROOT);
        String key = "marks" + filter + q;
        if (key.equals(lastFilter)) return;
        lastFilter = key;
        filteredMarks = marks.stream().filter(row -> filter == 0 || row.kind().category() == filter)
                .filter(row -> q.isEmpty() || markLabel(row).toLowerCase(Locale.ROOT).contains(q)
                        || row.coordinates().contains(q)).toList();
        if (renaming != null && !filteredMarks.contains(renaming)) renaming = null;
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
        if (tab == Tab.MARKS && next != 0 && markKind.category() != next) {
            markKind = switch (next) {
                case 1 -> Kind.MACHINE_ALLOW;
                case 2 -> Kind.WHITELIST;
                default -> Kind.PASSIVE;
            };
        }
        ui.setScrollOffset("wa_rows", 0);
    }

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
                hint(zhEn("机器白名单为空，请先添加机器。", "Allow list empty. Add a machine to use it."), top, true);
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
        String title = picking ? zhEn("选择控制器", "Choose controller")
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
        if (station.type == StationType.GT_MULTIBLOCK && rules.binding(station.pos) != null)
            detail += zhEn(" · 手动绑定", " · Manual ports");
        textRow(station.displayName, detail, ry, statusX - x - 22, palette.ink);
        if (!exception.isEmpty()) sub.draw(exception, statusX, ry + 14, row.available() ? palette.muted : palette.trmWarn());
        Runnable open = () -> stationMenu(row);
        ui.addHit(x, ry, quickX - x, 44, open, open);
        MachineRule current = mark(station.pos, box);
        boolean allowed = current == MachineRule.WHITELIST;
        // 黑名单必须从菜单明确解除，避免误点一次就把禁用的机器放行。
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
                    LiquidCommanderScreen.formatStationType(station.type) + "  " + station.pos, mx, my);
        }
        ui.icon(menuX, ry + 7, 30, Icon.MORE, "text",
                box ? zhEn("名单与存取", "Rules and transfers") : zhEn("机器操作", "Machine actions"), mx, my, open);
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
        if (st.type == StationType.GT_MULTIBLOCK)
            options.add(action(zhEn("绑定仓室", "Bind ports"), () -> openPorts(st.pos)));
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
        if (rules.binding(pos) != null || GtMachineInspector.portChoices(Minecraft.getMinecraft().theWorld, pos) != null)
            options.add(action(zhEn("绑定仓室", "Bind ports"), () -> openPorts(pos)));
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
