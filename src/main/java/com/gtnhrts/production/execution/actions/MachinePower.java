package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.lines.ProductionLineStore;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageCacheStore;
import com.gtnhrts.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.inventory.Container;
import net.minecraft.tileentity.TileEntity;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** 普通单方块接手前的开关借用。与订单断点分开，取消订单只留下复机义务。 */
public final class MachinePower {
    private MachinePower() {}

    enum State { STOPPING, STOPPED, STARTING, CHECK_FLUID, UNVERIFIED }
    private record Change(int meta, String machine, long when, State state, String facing) {}
    // 只有本连接、本次实际发出的停机才可用下一窗的关闭回读确认。磁盘上的意图不能授权复机。
    private static final Map<BlockPos3, WeakReference<TileEntity>> stopping = new LinkedHashMap<>();
    private static UUID player;
    private static final Map<BlockPos3, Change> changes = new LinkedHashMap<>();
    private static final java.util.Set<BlockPos3> warned = new java.util.HashSet<>();
    private static Object world;
    private static int dimension;
    private static Path file;
    private static boolean readFailed;

    public static void unload() {
        MachineCustody.clear();
        clearPower();
    }

    private static void clearPower() {
        changes.clear();
        stopping.clear();
        player = null;
        warned.clear();
        world = null;
        file = null;
        readFailed = false;
        visit = null;
        opening = null;
        window = null;
        cooldown = 0;
    }

    private static void bind(Minecraft mc) {
        var id = mc.thePlayer.getUniqueID();
        if (world != mc.theWorld || dimension != mc.thePlayer.dimension || !java.util.Objects.equals(player, id)) {
            clearPower();
            world = mc.theWorld;
            dimension = mc.thePlayer.dimension;
            player = id;
        }
        if (file != null || id == null || mc.mcDataDir == null) return;
        var key = StorageCacheStore.resolveCurrentWorldKey(mc);
        if (key == null || key.isEmpty() || key.equals("local_default")) return;
        var dir = mc.mcDataDir.toPath().resolve("config/gtnhrts/recovery");
        String name = key + "_d" + dimension + ".power";
        file = dir.resolve(id.toString()).resolve(name);
        boolean legacy = !Files.exists(file);
        var source = legacy ? dir.resolve(name) : file;
        if (!Files.exists(source)) return;
        var data = new Properties();
        try (var in = Files.newInputStream(source)) {
            data.load(in);
            for (var xyz : data.stringPropertyNames()) {
                var p = xyz.split(",");
                var v = data.getProperty(xyz).split(",", legacy ? 4 : 5);
                changes.putIfAbsent(new BlockPos3(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2])),
                        new Change(Integer.parseInt(v[0]), legacy ? v[3] : v[4], Long.parseLong(v[1]),
                                legacy ? State.UNVERIFIED : State.valueOf(v[2]), legacy ? "" : v[3]));
            }
        } catch (IOException | RuntimeException ex) {
            changes.clear();
            readFailed = true;
            TaskManager.sendChat(zhEn("无法读取机器复机记录，请核对工作开关", "Cannot read restart records. Check machine switches."));
        }
    }

    private static boolean save() {
        if (file == null || readFailed) return false;
        var data = new Properties();
        changes.forEach((p, c) -> data.setProperty(p.x + "," + p.y + "," + p.z,
                c.meta + "," + c.when + "," + c.state + "," + c.facing + "," + c.machine));
        try {
            Files.createDirectories(file.getParent());
            var tmp = file.resolveSibling(file.getFileName() + ".tmp");
            try (var out = Files.newOutputStream(tmp)) { data.store(out, null); }
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException ex) {
            TaskManager.sendChat(zhEn("无法保存机器复机记录，请核对工作开关", "Cannot save restart records. Check machine switches."));
            return false;
        }
    }

    static boolean record(Minecraft mc, WorldStation station, TileEntity tile, State state) {
        bind(mc);
        var previous = changes.put(station.pos, new Change(station.metaTileId, station.machineId,
                System.currentTimeMillis(), state, facing(tile)));
        if (mc.mcDataDir != null && !save() && state == State.STOPPING) {
            if (previous == null) changes.remove(station.pos);
            else changes.put(station.pos, previous);
            return false;
        }
        stopping.remove(station.pos);
        com.gtnhrts.FailureLog.event("接手机器工作开关 " + state + " @" + station.pos);
        return true;
    }

    /** 玩家接管开关时，只有首包的开机可销账。之后手动切换则撤销自动复机授权。 */
    public static void manualWindow(Minecraft mc, Container window) {
        if (!(window instanceof com.cleanroommc.modularui.screen.ModularContainer gui)
                || !(gui.getGuiData() instanceof com.cleanroommc.modularui.factory.PosGuiData data)) return;
        var pos = new BlockPos3(data.getX(), data.getY(), data.getZ());
        bind(mc);
        var change = changes.get(pos);
        if (change == null || !IdleOutputCleanup.matchesWindow(mc, window, pos)) return;
        var power = MachineProcessAction.powerSwitch(window);
        if (power == null) return;
        var previous = power.getChangeListener();
        power.setChangeListener(new Runnable() {
            boolean initial = true;
            public void run() {
                if (previous != null) previous.run();
                if (changes.get(pos) != change || window.windowId <= 0 || mc.thePlayer == null
                        || mc.thePlayer.openContainer != window || mc.theWorld != world) {
                    power.setChangeListener(previous);
                    return;
                }
                if (initial && power.getBoolValue()) {
                    power.setChangeListener(previous);
                    done(pos);
                } else if (!initial) {
                    power.setChangeListener(previous);
                    changes.put(pos, new Change(change.meta, change.machine, change.when, State.UNVERIFIED, change.facing));
                    stopping.remove(pos);
                    save();
                }
                initial = false;
            }
        });
    }

    static void sentStop(BlockPos3 pos, TileEntity tile) {
        stopping.put(pos, new WeakReference<>(tile));
    }

    static String facing(TileEntity tile) {
        return tile instanceof IGregTechTileEntity gt ? String.valueOf(gt.getFrontFacing()) : "";
    }

    static void done(BlockPos3 pos) {
        stopping.remove(pos);
        warned.remove(pos);
        if (changes.remove(pos) != null) {
            save();
            com.gtnhrts.FailureLog.event("已确认机器复机 @" + pos);
        }
    }

    static State pending(Minecraft mc, WorldStation station, TileEntity tile) {
        bind(mc);
        var c = changes.get(station.pos);
        if (c == null) return null;
        if (station.type != StationType.GT_SINGLEBLOCK || station.metaTileId != c.meta
                || !c.machine.equals(station.machineId) || !(tile instanceof IGregTechTileEntity gt)
                || gt.getMetaTileID() != c.meta || tile.isInvalid()
                || mc.theWorld.getTileEntity(station.pos.x, station.pos.y, station.pos.z) != tile
                || !facing(tile).equals(c.facing)) {
            // 短暂缺少区块数据或注册表滞后不抹账。确实看到了另一机型则撤销开机授权。
            if (tile instanceof IGregTechTileEntity actual && !tile.isInvalid()
                    && actual.getMetaTileID() > 0 && actual.getMetaTileID() != c.meta && c.state != State.UNVERIFIED) {
                changes.put(station.pos, new Change(c.meta, c.machine, c.when, State.UNVERIFIED, c.facing));
                save();
            }
            warn(station.pos, State.UNVERIFIED);
            return State.UNVERIFIED;
        }
        var sent = stopping.get(station.pos);
        return c.state == State.STOPPING && (sent == null || sent.get() != tile) ? State.UNVERIFIED : c.state;
    }

    static void warn(BlockPos3 pos, State state) {
        if (!warned.add(pos)) return;
        TaskManager.sendChat((state == State.UNVERIFIED
                ? zhEn("原机身份或停机回执不明，请手动核对工作开关 ", "Machine identity or stop unconfirmed. Check switch ")
                : state == State.CHECK_FLUID
                ? zhEn("续装余液未核实，请检查液位后手动复机 ", "Check remaining fluid before restarting manually ")
                : zhEn("未确认复机，将在原机附近重读工作开关 ", "Restart unconfirmed. Will recheck the switch nearby "))
                + "@" + pos);
    }

    private static WorldStation visit;
    private static WalkAndOpenAction opening;
    private static Container window;
    private static int cooldown;
    public static boolean visiting() { return visit != null; }

    private static boolean allowed(Minecraft mc, WorldStation station) {
        var p = station.pos;
        return station.type == StationType.GT_SINGLEBLOCK && mc.thePlayer.getDistanceSq(p.x + .5, p.y + .5, p.z + .5) <= 16
                && mc.theWorld.blockExists(p.x, p.y, p.z)
                && StorageAccessConfig.get().canOperateDirectly(station)
                && ProductionLineStore.get().findSingleMachineProxy(p) == null;
    }

    // 取消或重登后只在原机触手可及时核对，不启动旧订单、不跨基地自动寻路。
    public static boolean recoverNearby(Minecraft mc, boolean idle) {
        bind(mc);
        if (visit == null) {
            if (!idle || changes.isEmpty() || --cooldown > 0
                    || HeadlessContainerHelper.getOpenServerContainer(mc) != null
                    || HeadlessContainerHelper.shouldYieldContainerActions(mc)
                    || mc.thePlayer.inventory.getItemStack() != null) return false;
            cooldown = 60;
            for (var pos : changes.keySet()) {
                if (mc.thePlayer.getDistanceSq(pos.x + .5, pos.y + .5, pos.z + .5) > 16
                        || !mc.theWorld.blockExists(pos.x, pos.y, pos.z)) continue;
                var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
                if (tile == null) continue;
                var station = StationRegistry.get().getStationAt(pos);
                if (station == null) {
                    // 重登后设备列表可能尚未重建，仍要按真实方块和当前工作范围复核。
                    station = GtMachineInspector.inspectTileEntity(mc.theWorld, tile, pos);
                    if (station == null || !StorageAccessConfig.get().isPublicStationPermitted(station,
                            com.gtnhrts.navigation.control.InputOverrideHandler.getPlayerFeet(mc.thePlayer))) continue;
                }
                if (allowed(mc, station)) {
                    var state = pending(mc, station, tile);
                    if (state == State.UNVERIFIED || state == State.CHECK_FLUID) {
                        warn(pos, state);
                        continue;
                    }
                    visit = station;
                    opening = WalkAndOpenAction.powerMachine(pos, station.displayName, null, true);
                    opening.delegateWindowClosingToSession();
                    return true;
                }
            }
            return false;
        }
        if (!idle || !allowed(mc, visit) || HeadlessContainerHelper.isPlayerOwnedWindow(mc)
                || mc.thePlayer.inventory.getItemStack() != null) return end(mc, false);
        var pos = visit.pos;
        var tile = mc.theWorld.getTileEntity(pos.x, pos.y, pos.z);
        if (tile == null) return end(mc, false);
        var state = pending(mc, visit, tile);
        if (state == null || state == State.UNVERIFIED || state == State.CHECK_FLUID) return end(mc, false);
        if (window == null) {
            var status = opening.tick(mc);
            if (status == IExecutionStep.Status.RUNNING) return true;
            window = HeadlessContainerHelper.getOpenServerContainer(mc);
            if (status != IExecutionStep.Status.DONE) {
                if (!opening.ownsMachineWindow(window)) window = null;
                return end(mc, true);
            }
        }
        if (window == null || window != HeadlessContainerHelper.getOpenServerContainer(mc)
                || !IdleOutputCleanup.matchesWindow(mc, window, pos)) {
            window = null;
            return end(mc, true);
        }
        var power = MachineProcessAction.powerSwitch(window);
        if (power == null || !opening.powerSynced(window)) return end(mc, true);
        if (power.getBoolValue()) {
            done(pos);
            return end(mc, false);
        }
        // STARTING 仍关闭是真实的失败回读。保留复机义务，退避后再试。
        if (state == State.STARTING) {
            record(mc, visit, tile, State.STOPPED);
            return end(mc, true);
        }
        record(mc, visit, tile, State.STARTING);
        power.setBoolValue(true);
        return end(mc, false); // 下一次新窗口读到开启才销账
    }

    public static boolean end(Minecraft mc, boolean warn) {
        if (visit == null) return false;
        if (warn) warn(visit.pos, State.STARTING);
        var outstanding = changes.remove(visit.pos);
        if (outstanding != null) changes.put(visit.pos, outstanding);
        if (mc != null && mc.theWorld == world && mc.thePlayer != null) {
            if (window == null) {
                var current = HeadlessContainerHelper.getOpenServerContainer(mc);
                if (opening.ownsMachineWindow(current)) window = current;
            }
            if (window == null) opening.cancel(mc);
            else if (window == HeadlessContainerHelper.getOpenServerContainer(mc)
                    && !HeadlessContainerHelper.isPlayerOwnedWindow(mc)) HeadlessContainerHelper.closeServerContainerSafely(mc);
        }
        visit = null;
        opening = null;
        window = null;
        cooldown = warn ? 600 : 20;
        return true;
    }
}
