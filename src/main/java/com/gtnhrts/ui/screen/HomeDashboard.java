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
    private int busy, idle;
    private record LayoutKey(List<BlockPos3> positions, List<String> shortcuts, long revision, boolean machines, boolean resume) {}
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
        layoutKey = null;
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

    Object layoutKey(boolean recoverable, String summary) {
        recoveryText = summary == null ? "" : summary;
        if (layoutKey == null || recoverable != resume || showMachines != layoutKey.machines) {
            resume = recoverable;
            layoutKey = new LayoutKey(machines.stream().map(row -> row.station.pos).toList(),
                    patterns.stream().limit(6).map(row -> row.key.canonicalKey()).toList(), revision, showMachines, resume);
        }
        return layoutKey;
    }

    void build(CommanderWidgets k, OrderBoard board, Consumer<StationSnapshot> locate, Runnable workArea, Runnable more) {
        var p = k.colors;
        int gap = k.pad;
        var layout = HomeLayout.fit(k.body, gap, resume);
        boolean compact = layout.tabbed();
        if (compact) {
            var tabs = layout.tabs();
            k.tabs(tabs.before(38), new String[]{zhEn("当前任务", "Orders"), zhEn("机器状态", "Machines")},
                    showMachines ? 1 : 0, index -> { showMachines = index == 1; host.refreshView(); });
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
        var orders = layout.queue();
        var equipment = layout.machines();
        if (!compact || !showMachines) {
            k.surface(orders);
            board.home(k, orders.inset(gap));
        }
        if (!compact || showMachines) {
            k.surface(equipment);
            equipment(k, equipment.inset(gap), locate, workArea, compact ? null : more);
        }
        if (layout.shortcuts().h() > 0) shortcuts(k, layout.shortcuts(), layout.shortcutCount(patterns.size()));
    }

    private void shortcuts(CommanderWidgets k, CommanderBounds area, int count) {
        var p = k.colors;
        var header = area.top(29);
        k.title(header.before(134), zhEn("常用配方", "Quick recipes"));
        k.button(header.right(120), zhEn("我的配方", "My recipes"), Icon.CHEVRON_RIGHT, Style.TEXT, null,
                () -> host.openCraftingSubTab("pinned"));
        var shelf = area.below(33);
        if (patterns.isEmpty()) {
            k.button(shelf, zhEn("添加常用配方", "Save a recipe"), Icon.PLUS, Style.OUTLINE, null,
                    () -> host.openCraftingSubTab("pinned"));
            return;
        }
        int slots = Math.max(count, Math.min(4, shelf.w() / 116));
        for (int i = 0; i < count; i++) {
            int index = i;
            var shortcut = patterns.get(i);
            var b = shelf.cell(i, slots, k.pad);
            int size = Math.min(54, Math.min(b.w() / 2, Math.max(20, b.h() - 30)));
            var button = k.action(b.w(), b.h(), (w, h, over) -> {
                rect(0, 0, w, h, 6, over ? p.accent : p.border);
                rect(1, 1, w - 2, h - 2, 5, over ? p.hover : p.surface);
                center(shortcut.key.displayName, 4, h - 27, w - 8, 25, 13, p.ink);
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
        var header = area.top(32);
        k.title(header.before(126), zhEn("机器状态", "Machines"));
        k.button(header.right(more != null ? 116 : 82).left(82), zhEn("工作区", "Workspace"), Style.TEXT, browse);
        if (more != null) k.icon(header.right(30), Icon.MORE, zhEn("更多操作", "More actions"), more);
        k.paint(area.below(32).top(39), (w, h, hover) -> {
            int total = machines.size();
            int rest = Math.max(0, total - busy - idle);
            text(zhEn("使用中 ", "Busy ") + busy, 0, 0, w / 3, 26, 12, p.ink);
            center(zhEn("空闲 ", "Idle ") + idle, w / 3, 0, w / 3, 26, 12, p.muted);
            right(zhEn("其他 ", "Other ") + rest, w * 2 / 3, 0, w / 3, 26, 12, rest > 0 ? p.trmWarn() : p.muted);
            rect(0, 29, w, 5, 2, p.border);
            if (total == 0) return;
            rect(0, 29, w * busy / total, 5, 2, p.trmOk());
            rect(w - w * rest / total, 29, w * rest / total, 5, 2, p.trmWarn());
            if (hover) k.tooltip(zhEn("这些机器已停用，或暂时看不到状态",
                    "Other includes unavailable or excluded machines"));
        });
        var list = area.below(76);
        if (machines.isEmpty()) {
            k.button(list.top(32), zhEn("查找附近的机器", "Scan for machines"), Style.OUTLINE, host::rescanHome);
            return;
        }
        int height = Math.min(34, Math.max(28, list.h() / 7));
        k.list("home_devices", list, machines.size(), i -> {
            var ref = machines.get(i).station;
            int art = height - 10;
            var button = k.action(list.w() - 8, height, (w, h, over) -> {
                if (i >= machines.size()) return;
                var row = machines.get(i);
                var state = row.state;
                if (over) rect(0, 0, w, h, 4, p.hover);
                rect(0, h - 1, w, 1, 0, p.trmHairline());
                int color = switch (state) {
                    case PROCESSING -> p.trmOk();
                    case BLOCKED, CHECK_OUTPUT, LOADING -> p.trmWarn();
                    default -> p.muted;
                };
                int used = Math.min(104, w / 3);
                text(ref.displayName, art + 8, 0, w - used - art - 10, h, 13, over ? p.accent : p.ink);
                right(machineState(state), w - used, 0, used - 4, h, 12, color);
                if (over) k.tooltip(ref.displayName + " · " + ref.pos + (row.order.isEmpty() ? "" : " · " + row.order));
            }, mouse -> {
                if (mouse == 0) locate.accept(ref);
                else if (mouse == 1) ui.runStandalone(host.pointerX(), host.pointerY(), zhEn("前往机器", "walk to machine"),
                        () -> toast.accept(RtsUiApi.crafting().walkToStation(ref.pos).message));
            });
            return button.child(display(null, deviceIcon(ref.station), art).pos(0, 5));
        });
    }

    static ItemStack deviceIcon(WorldStation station) {
        if (station == null || WorldStation.isZeroWalkVirtualStorage(station.pos)) return null;
        if (station.metaTileId > 0 && (station.type == StationType.GT_MULTIBLOCK || station.type == StationType.GT_SINGLEBLOCK))
            return ItemKeyAdapter.toStack(ItemKey.of("gregtech:gt.blockmachines", station.metaTileId));
        var level = Minecraft.getMinecraft().theWorld;
        var pos = station.pos;
        if (level == null || !level.blockExists(pos.x, pos.y, pos.z)) return null;
        var block = level.getBlock(pos.x, pos.y, pos.z);
        var item = net.minecraft.item.Item.getItemFromBlock(block);
        return item == null ? null : new ItemStack(item, 1, level.getBlockMetadata(pos.x, pos.y, pos.z));
    }

    static String machineState(HomeStatus.Machine state) {
        return switch (state) {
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
