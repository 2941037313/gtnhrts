package com.gtnhrts.ui.screen;

import com.gtnhrts.api.ui.CraftingUiApi.StationSnapshot;
import com.gtnhrts.api.ui.RtsUiApi;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.nei.NeiFavoriteRecipes;
import com.gtnhrts.production.execution.ActiveMachineRun;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.world.WorldStation;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.EnderIoMachine;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntityFurnace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Home side panels. Read world data on the station snapshot cadence, never from a draw loop. */
final class HomeDashboard {
    record Pattern(ItemKey key, ItemStack icon, String pin, int stock, boolean used) {}
    private record MachineRow(StationSnapshot station, HomeStatus.Machine state, String order) {}

    private final LiquidWidgets ui;
    private final LiquidCommanderScreen host;
    private final Consumer<String> toast;
    private final List<Pattern> patterns = new ArrayList<>();
    private final List<MachineRow> machines = new ArrayList<>();
    private int busy, idle, faults;
    private record MachineKey(BlockPos3 pos, StationType type, String id, int meta, String name) {
        MachineKey(StationSnapshot st) { this(st.pos, st.type, st.machineId, st.station.metaTileId, st.displayName); }
        boolean matches(StationSnapshot st) {
            return pos.equals(st.pos) && type == st.type && meta == st.station.metaTileId
                    && java.util.Objects.equals(id, st.machineId) && java.util.Objects.equals(name, st.displayName);
        }
    }
    private record LayoutKey(List<MachineKey> positions, List<String> shortcuts, long revision, boolean machines, boolean resume) {}
    private LayoutKey layoutKey;
    private boolean showMachines;
    private boolean resume;
    private String recoveryText = "";
    private long revision = -1;
    private Object world;

    HomeDashboard(LiquidWidgets ui, LiquidCommanderScreen host, Consumer<String> toast) {
        this.ui = ui;
        this.host = host;
        this.toast = toast;
    }


    boolean stale(Minecraft mc) {
        return world != mc.theWorld || revision != ProductionQueue.get().manualPinsRevision();
    }

    void refresh(Minecraft mc, List<StationSnapshot> stations, BlockPos3 feet) {
        world = mc.theWorld;
        var queue = ProductionQueue.get();
        revision = queue.manualPinsRevision();
        patterns.clear();
        machines.clear();
        busy = idle = faults = 0;
        layoutKey = null;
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
                    && station.type != StationType.VANILLA_FURNACE && station.type != StationType.RAILCRAFT_COKE_OVEN
                    && station.type != StationType.ENDER_IO) continue;
            var run = assigned.get(station.pos);
            var access = StorageAccessConfig.get().stationAccess(station.station, feet);
            boolean allowed = access == StorageAccessConfig.Access.ALLOWED;
            boolean fault = station.station.inspectionFailed() || access == StorageAccessConfig.Access.ATTACHMENT
                    || allowed && station.station.isUnderpowered();
            var state = fault ? HomeStatus.Machine.FAULT : HomeStatus.machine(activity(mc, station.station), run != null,
                    run != null && run.hasRemainingInputsToLoad(),
                    run != null && (run.outputBlockedByInventory || run.waitingForCellsVisits > 0),
                    run != null && (run.sawActive || run.everSawActivity || run.collectedOutput > 0), allowed);
            String product = run == null ? "" : run.stage.recipe.primaryOutput.displayName
                    + "  " + run.collectedOutput + "/" + run.stage.expectedOutputCount;
            machines.add(new MachineRow(station, state, product));
            if (state.fault()) faults++;
            if (state.busy()) busy++;
            if (state == HomeStatus.Machine.IDLE) idle++;
        }
        machines.sort(Comparator.comparing(MachineRow::state).thenComparingDouble(row -> row.station.distanceBlocks));
    }

    /** null is a missing signal, distinct from a confirmed inactive machine. */
    static Boolean activity(Minecraft mc, WorldStation station) {
        BlockPos3 p = station.getTelemetryPos();
        if (mc == null || mc.theWorld == null || !mc.theWorld.blockExists(p.x, p.y, p.z)) return null;
        var tile = mc.theWorld.getTileEntity(p.x, p.y, p.z);
        if (tile == null || tile.isInvalid()) return null;
        if (station.type == StationType.ENDER_IO) {
            var machine = EnderIoMachine.forTile(tile);
            return machine != null && machine.id.equals(station.machineId)
                    ? EnderIoMachine.active(tile) : null;
        }
        if (station.type == StationType.RAILCRAFT_COKE_OVEN) return MachineProcessAction.isRailcraftCokeOvenCooking(tile);
        if (station.type == StationType.VANILLA_FURNACE)
            return tile instanceof TileEntityFurnace oven ? oven.isBurning() : null;
        return GtMachineInspector.observedActivity(tile, station.metaTileId);
    }

    Object layoutKey(boolean recoverable, String summary) {
        recoveryText = summary == null ? "" : summary;
        if (layoutKey == null || recoverable != resume || showMachines != layoutKey.machines) {
            resume = recoverable;
            layoutKey = new LayoutKey(machines.stream().map(row -> new MachineKey(row.station)).toList(),
                    patterns.stream().limit(6).map(row -> row.key.canonicalKey()).toList(), revision, showMachines, resume);
        }
        return layoutKey;
    }

    void build(CommanderWidgets k, OrderBoard board, Consumer<StationSnapshot> locate, Runnable workArea, Runnable more) {
        var p = k.colors;
        int gap = CommanderBounds.GAP;
        var layout = HomeLayout.fit(k.body, resume, patterns.size());
        boolean compact = layout.tabbed();
        if (compact) {
            var tabs = layout.tabs();
            k.tabs(tabs.before(38), new String[]{zhEn("当前任务", "Orders"), zhEn("机器状态", "Machines")},
                    new Icon[]{Icon.LIST, Icon.CUBE_3D}, showMachines ? 1 : 0, index -> { showMachines = index == 1; host.refreshView(); });
            k.icon(tabs.right(30), Icon.MORE, zhEn("更多操作", "More"), more);
        }
        if (resume) {
            var banner = layout.recovery();
            k.paint(banner.before(110), (w, h, hover) -> {
                String msg = recoveryText.isBlank() ? zhEn("上次合成还没结束", "You have an unfinished order") : recoveryText;
                text(msg, 0, 0, w, h, 12, p.trmWarn());
                if (hover) k.tooltip(msg);
            });
            k.button(banner.right(105), zhEn("继续上次合成", "Resume order"), Style.OUTLINE, host::resumeJob);
        }
        if (!compact || !showMachines) board.home(k, layout);
        if (!compact || showMachines) {
            var equipment = layout.machineCard(machines.size());
            k.surface(equipment);
            equipment(k, equipment.inset(gap), locate, workArea, compact ? null : more);
        }
        if (layout.shortcuts().h() > 0) {
            k.section(layout.shortcuts());
            shortcuts(k, layout.shortcuts(), layout.shortcutCount(patterns.size()));
        }
    }

    private void shortcuts(CommanderWidgets k, CommanderBounds area, int count) {
        var p = k.colors;
        Runnable open = () -> host.openCraftingSubTab("pinned");
        if (count == 0) {
            k.button(area.left(124), zhEn("添加常用配方", "Add recipe"), Icon.PLUS, Style.TEXT, null, open);
            return;
        }
        var header = area.left(88);
        k.title(header.top(26), zhEn("常用配方", "Recipes"), Icon.HEART);
        k.button(header.bottom(26), zhEn("我的配方 ›", "View all ›"), Style.TEXT, open);
        var shelf = area.after(92).left(count * 148);
        for (int i = 0; i < count; i++) {
            int index = i;
            var shortcut = patterns.get(i);
            var b = shelf.cell(i, count, 4);
            int size = Math.min(28, b.h() - 25);
            var button = k.action(b.w(), b.h(), (w, h, over) -> {
                tileBackground(p, 0, 0, w, h, over, false);
                center(shortcut.key.displayName, 4, h - 23, w - 8, 20, 12, p.ink);
                if (over && index < patterns.size()) k.tooltip(shortcut.key.displayName + " · "
                        + zhEn("库存 ", "Stock ") + HomeStatus.count(shortcut.key, patterns.get(index).stock)
                        + zhEn(" · 左键选数量，右键加入队列", " · Left for amount, right to queue"));
            }, mouse -> {
                if (!shortcut.pin.equals(ProductionQueue.get().patternFor(shortcut.key))) {
                    toast.accept(zhEn("配方已变化，请重新选择", "The recipe changed. Select again."));
                    return;
                }
                if (mouse == 0) host.openQuantityPicker(shortcut.key, shortcut.icon, shortcut.pin);
                else if (mouse == 1) host.enqueuePattern(shortcut);
            });
            button.child(display(shortcut.key, shortcut.icon == null ? ItemKeyAdapter.toStack(shortcut.key) : shortcut.icon,
                    size).pos((b.w() - size) / 2, Math.max(1, (b.h() - 24 - size) / 2)));
            k.root.child(button.pos(b.x(), b.y()));
        }
    }

    private void equipment(CommanderWidgets k, CommanderBounds area, Consumer<StationSnapshot> locate, Runnable browse, Runnable more) {
        var p = k.colors;
        var header = area.top(28);
        var title = header.before(more != null ? 118 : 84);
        k.title(faults == 0 ? title : title.before(74), zhEn("机器状态", "Machines"), Icon.CUBE_3D);
        k.paint(title.right(72), (w, h, over) -> {
            if (faults == 0) return;
            rect(0, 4, w, h - 8, 4, p.trmDangerSoft());
            center(zhEn("! 故障 ", "! Faults ") + faults, 0, 0, w, h, 11, p.trmDanger());
        });
        k.button(header.right(more != null ? 116 : 82).left(82), zhEn("工作区", "Workspace"), Icon.LINES, Style.TEXT, null, browse);
        if (more != null) k.icon(header.right(30), Icon.MORE, zhEn("更多操作", "More actions"), more);
        if (machines.isEmpty()) {
            k.button(area.below(36).top(32), zhEn("查找附近的机器", "Scan for machines"), Style.OUTLINE, host::rescanHome);
            return;
        }
        k.paint(area.below(28).top(24), (w, h, hover) -> {
            int rest = Math.max(0, machines.size() - busy - idle - faults);
            text(zhEn("使用中 ", "Busy ") + busy, 0, 0, w / 3, h, 11, p.ink);
            center(zhEn("空闲 ", "Idle ") + idle, w / 3, 0, w / 3, h, 11, p.muted);
            if (rest > 0) right(zhEn("其他 ", "Other ") + rest, w * 2 / 3, 0, w / 3, h, 11, p.muted);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            if (hover && rest > 0) k.tooltip(zhEn("其他包括不可用或暂时看不到状态的机器",
                    "Other includes unavailable or excluded machines"));
        });
        var list = area.below(HomeLayout.MACHINE_HEADER);
        var refs = layoutKey.positions;
        k.virtualList("home_devices", list, refs.size(), HomeLayout.MACHINE_ROW, 18, null,
                i -> i < machines.size() && refs.get(i).matches(machines.get(i).station)
                        ? deviceIcon(machines.get(i).station.station) : null, (i, w, h, over) -> {
            if (i >= machines.size()) return;
            var row = machines.get(i);
            var ref = row.station;
            if (!refs.get(i).matches(ref)) return;
            var state = row.state;
            if (over) rect(0, 0, w, h, 3, p.hover);
            rect(0, h - 1, w, 1, 0, p.trmHairline());
            if (state.fault()) rect(0, 1, 3, h - 2, 0, p.trmDanger());
            int color = switch (state) {
                case FAULT, BLOCKED -> p.trmDanger();
                case PROCESSING -> p.trmOk();
                case CHECK_OUTPUT, LOADING -> p.trmWarn();
                default -> p.muted;
            };
            int used = Math.min(104, w / 3);
            text(ref.displayName, 28, 0, w - used - 32, h, 12, over ? p.accent : p.ink);
            right(machineState(state), w - used, 0, used - 4, h, 11, color);
            if (over) {
                String message = ref.station.inspectionFailed() ? ref.station.blast.description() : machineState(state);
                k.tooltip(ref.displayName + " · " + ref.pos + " · " + message + (row.order.isEmpty() ? "" : " · " + row.order));
            }
        }, (i, mouse) -> {
            if (i >= machines.size()) return;
            var ref = machines.get(i).station;
            if (!refs.get(i).matches(ref)) return;
            if (mouse == 0) locate.accept(ref);
            else if (mouse == 1) ui.runStandalone(host.pointerX(), host.pointerY(), zhEn("前往机器", "Walk to machine"),
                    () -> toast.accept(RtsUiApi.crafting().walkToStation(ref.pos).message));
        });
    }

    static ItemStack deviceIcon(WorldStation station) {
        return DeviceIcons.icon(station);
    }

    static String machineState(HomeStatus.Machine state) {
        return switch (state) {
            case FAULT -> zhEn("设备故障", "Fault");
            case BLOCKED -> zhEn("无法收取", "Blocked");
            case LOADING -> zhEn("等待补料", "Needs inputs");
            case CHECK_OUTPUT -> zhEn("请检查产物", "Check outputs");
            case PROCESSING -> zhEn("加工中", "Processing");
            case RESERVED -> zhEn("已占用", "Reserved");
            case IDLE -> zhEn("空闲", "Idle");
            case UNKNOWN -> zhEn("状态未知", "Unknown");
            case EXCLUDED -> zhEn("不可用", "Unavailable");
        };
    }
}
