package com.rtsforeman.legacy.building.maintenance;

import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildDeviceCatalog;
import com.rtsforeman.legacy.building.construction.MinecraftBuildWorldView;
import com.rtsforeman.legacy.production.execution.actions.MultiblockProcessAction;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;

/**
 * S5 P1：把实时 Minecraft 世界采样成纯数据 {@link MaintenanceObservation}（只读，不走路、不开窗、不消耗工具）。
 *
 * <p>这里<b>唯一</b>读取世界/TE/背包的地方。所有“看不到 / 未同步 / 无法判断”的字段保持 {@code null}，
 * 让 {@link MaintenanceRules} 得到 UNKNOWN 而不是 HEALTHY。</p>
 *
 * <p>控制器读数有两个来源：</p>
 * <ul>
 *   <li><b>被动</b>：{@link GtMachineInspector#controllerErrors(World, BlockPos3, long)} 在最近 5 秒内收到过
 *       GT 界面同步（例如玩家/生产任务刚开过这个控制器）时直接可用；不需要走路。它拿不到 GUI 的
 *       {@code powerSwitch}，所以没有显式探测时多方块永远不会仅凭被动读数判成 HEALTHY。</li>
 *   <li><b>显式探测</b>：未来 S5.1 的控制器探测动作读到的 errorID + powerSwitch 通过
 *       {@link #withControllerProbe(MaintenanceObservation, int, Boolean, Boolean, Boolean, Boolean)} 合并进来。</li>
 * </ul>
 */
public final class MaintenanceInspector {
    /** GT/IC2 工具箱与消耗品（与 StageSupplies / MultiblockProcessAction 的口径一致）。 */
    private static final ItemKey GT_TOOLBOX = MaintenanceTools.GT_TOOLBOX;
    private static final ItemKey IC2_TOOLBOX = MaintenanceTools.IC2_TOOLBOX;
    private static final ItemKey DUCT_TAPE = MaintenanceTools.DUCT_TAPE;
    private static final ItemKey SOFT_MALLET = MaintenanceTools.SOFT_MALLET;

    /** 被动控制器读数只接受最近这么久的界面同步（也保证 doesMultiblockNeedMaintenance 的 5s 窗口有效）。 */
    private static final long PASSIVE_SYNC_WINDOW_NANOS = 5_000_000_000L;

    private MaintenanceInspector() {
    }

    // ------------------------------------------------------------------
    //  工具可用性（每轮巡检采样一次，不按目标重复扫仓储）
    // ------------------------------------------------------------------

    /** 背包 / 仓储里的维护工具可用性；{@code null} = 不知道（玩家/仓储未就绪）。 */
    public static final class ToolAvailability {
        public final Boolean toolboxInInventory;
        public final Boolean ductTapeInInventory;
        public final Boolean malletInInventory;
        public final Boolean toolboxInStorage;
        public final Boolean ductTapeInStorage;
        public final Boolean malletInStorage;

        ToolAvailability(Boolean toolboxInInventory, Boolean ductTapeInInventory, Boolean malletInInventory,
                         Boolean toolboxInStorage, Boolean ductTapeInStorage, Boolean malletInStorage) {
            this.toolboxInInventory = toolboxInInventory;
            this.ductTapeInInventory = ductTapeInInventory;
            this.malletInInventory = malletInInventory;
            this.toolboxInStorage = toolboxInStorage;
            this.ductTapeInStorage = ductTapeInStorage;
            this.malletInStorage = malletInStorage;
        }

        /** 没有任何信息：全部 null（规则层不会据此报缺工具）。 */
        public static ToolAvailability unknown() {
            return new ToolAvailability(null, null, null, null, null, null);
        }

        /**
         * 采样当前玩家背包是否带“可用的”维护工具箱（带非空 NBT）/胶带/软锤，以及公共仓储里是否有候选。
         * 工具箱优先于胶带；只包含主背包（与现有 findDuctTapeOrToolboxSlot / findSoftMalletSlot 口径一致）。
         */
        public static ToolAvailability sample(Minecraft mc) {
            if (mc == null || mc.thePlayer == null || mc.thePlayer.inventory == null) return unknown();
            boolean toolboxInv = false;
            boolean tapeInv = false;
            try {
                int slot = MultiblockProcessAction.findDuctTapeOrToolboxSlot(mc);
                if (slot >= 0 && slot < mc.thePlayer.inventory.mainInventory.length) {
                    ItemStack st = mc.thePlayer.inventory.mainInventory[slot];
                    if (isToolboxStack(st)) toolboxInv = true;
                    else tapeInv = true;
                }
            } catch (Throwable ignored) {
            }
            boolean malletInv = false;
            try {
                malletInv = MultiblockProcessAction.findSoftMalletSlot(mc) >= 0;
            } catch (Throwable ignored) {
            }
            Boolean hasToolbox = null;
            Boolean hasTape = null;
            Boolean hasMallet = null;
            try {
                StationRegistry reg = StationRegistry.get();
                hasToolbox = !reg.findStoragesContaining(GT_TOOLBOX).isEmpty()
                        || !reg.findStoragesContaining(IC2_TOOLBOX).isEmpty();
                hasTape = !reg.findStoragesContaining(DUCT_TAPE).isEmpty();
                hasMallet = !reg.findStoragesContaining(SOFT_MALLET).isEmpty();
            } catch (Throwable ignored) {
            }
            return new ToolAvailability(toolboxInv, tapeInv, malletInv, hasToolbox, hasTape, hasMallet);
        }

        private static boolean isToolboxStack(ItemStack st) {
            if (st == null || st.getItem() == null) return false;
            String simple = st.getItem().getClass().getSimpleName();
            return "ItemGTToolbox".equals(simple) || "ItemToolbox".equals(simple);
        }

        /** 只用于服务端/测试判断“是否需要工具”的合并口径。 */
        public boolean needsStorageTool() {
            boolean inv = Boolean.TRUE.equals(toolboxInInventory) || Boolean.TRUE.equals(ductTapeInInventory);
            boolean store = Boolean.TRUE.equals(toolboxInStorage) || Boolean.TRUE.equals(ductTapeInStorage);
            return !inv && store;
        }
    }

    // ------------------------------------------------------------------
    //  浅层采样
    // ------------------------------------------------------------------

    /** 实时身份：GT 单方块/多方块（含结构未成型、只有 metaId 可比的控制器）+ 原版熔炉；其它返回 null。 */
    public static WorldStation liveStation(World world, TileEntity te, BlockPos3 pos) {
        if (te == null || pos == null) return null;
        WorldStation ws = null;
        try {
            ws = GtMachineInspector.inspectTileEntity(world, te, pos);
        } catch (Throwable ignored) {
        }
        if (ws != null) return ws;
        if (te instanceof TileEntityFurnace) return WorldStation.vanillaFurnace(pos);
        return null;
    }

    /**
     * 采样一个监视目标（廉价、只读）。不加载区块、不打开界面、不操作玩家。
     *
     * @param controllerSinceNanos 上一次查看控制器同步的 nanoTime；只接受其之后的新同步。
     *                             传 0 或负数表示用“最近 5 秒”的窗口。
     * @param tools                本轮采样的工具可用性（可传 null = 不知道）。
     */
    public static MaintenanceObservation observeShallow(Minecraft mc, StationWatch watch, long now,
                                                        long controllerSinceNanos, ToolAvailability tools) {
        if (watch == null) return null;
        ToolAvailability t = tools == null ? ToolAvailability.unknown() : tools;
        if (watch.controllerPos == null) {
            return MaintenanceObservation.unloaded(watch.id, now);
        }
        World world = mc == null ? null : mc.theWorld;
        if (world == null || world.provider == null || world.provider.dimensionId != watch.dimensionId) {
            return MaintenanceObservation.unloaded(watch.id, now);
        }
        BlockPos3 pos = watch.controllerPos;
        try {
            if (pos.y < 0 || pos.y > 255 || !world.blockExists(pos.x, pos.y, pos.z)) {
                return MaintenanceObservation.unloaded(watch.id, now);
            }
        } catch (Throwable ignored) {
            return MaintenanceObservation.unloaded(watch.id, now);
        }

        MinecraftBuildWorldView view = new MinecraftBuildWorldView(world);
        TileEntity te;
        try {
            te = world.getTileEntity(pos.x, pos.y, pos.z);
        } catch (Throwable ignored) {
            te = null;
        }
        if (te == null) {
            boolean replaceable;
            try {
                replaceable = view.isReplaceable(pos.x, pos.y, pos.z);
            } catch (Throwable ignored) {
                return MaintenanceObservation.unloaded(watch.id, now);
            }
            if (replaceable) {
                MaintenanceObservation.Builder b = MaintenanceObservation.builder(
                        watch.id, now, MaintenanceObservation.Presence.MISSING);
                applyTools(b, t);
                return b.build();
            }
            MaintenanceObservation.Builder b = MaintenanceObservation.builder(
                    watch.id, now, MaintenanceObservation.Presence.REPLACED);
            b.identityMatches(false);
            applyTools(b, t);
            return b.build();
        }

        WorldStation live = liveStation(world, te, pos);
        Boolean identity = live != null ? matchesIdentity(watch, live) : fallbackIdentity(watch, te);
        boolean replaced = Boolean.FALSE.equals(identity);
        MaintenanceObservation.Presence presence = replaced
                ? MaintenanceObservation.Presence.REPLACED : MaintenanceObservation.Presence.PRESENT;
        MaintenanceObservation.Builder b = MaintenanceObservation.builder(watch.id, now, presence);
        b.identityMatches(identity);
        applyTools(b, t);
        if (replaced) return b.build();

        Boolean stationPermitted = null;
        try {
            stationPermitted = StationRegistry.get().getStationAt(pos) != null;
        } catch (Throwable ignored) {
        }
        b.stationPermitted(stationPermitted);

        Boolean deviceSupported = null;
        if (watch.source == WatchSource.BUILT_BY_ORDER) {
            try {
                BuildDevice device = BuildDeviceCatalog.get().forMachine(watch.machineId, 0);
                deviceSupported = device != null && device.enabled;
            } catch (Throwable ignored) {
            }
        }
        b.deviceSupported(deviceSupported);

        boolean multiblock = "GT_MULTIBLOCK".equalsIgnoreCase(watch.stationType)
                || (live != null && live.type == StationType.GT_MULTIBLOCK);
        if (watch.stationType.isEmpty() && live == null) b.multiblock(null);
        else b.multiblock(multiblock);

        Boolean active = null;
        try {
            if (te instanceof IGregTechTileEntity gte) {
                active = GtMachineInspector.observedActivity(te, Math.max(0, watch.metaTileId));
            } else if (te instanceof TileEntityFurnace furnace) {
                active = furnace.isBurning();
            }
        } catch (Throwable ignored) {
        }
        b.active(active);
        b.underpowered(live != null ? live.isUnderpowered() : null);

        if (!multiblock) {
            readSingleblockHealth(te, b, live);
        } else if (!Boolean.FALSE.equals(identity)) {
            readPassiveController(world, pos, watch, live, b, controllerSinceNanos);
        }
        return b.build();
    }

    /** 仅电力 GT 单方块的“疑似”与输出槽读数；任何读不到的部分保持 null。 */
    private static void readSingleblockHealth(TileEntity te, MaintenanceObservation.Builder b, WorldStation live) {
        if (!(te instanceof IGregTechTileEntity gte)) return;
        if (live != null && live.type == StationType.GT_MULTIBLOCK) return;
        try {
            b.storedEu(gte.getStoredEU());
            b.euCapacity(gte.getEUCapacity());
        } catch (Throwable ignored) {
        }
        try {
            GtMachineInspector.SlotLayout layout = GtMachineInspector.inspectSlotLayout(te);
            if (layout == null) return;
            int size = gte.getSizeInventory();
            int inputsUsed = 0;
            if (layout.inputCount > 0) {
                for (int i = 0; i < layout.inputCount; i++) {
                    int slot = layout.inputStart + i;
                    if (slot < 0 || slot >= size) continue;
                    ItemStack st = gte.getStackInSlot(slot);
                    if (st != null && st.stackSize > 0) inputsUsed++;
                }
                b.hasInputs(inputsUsed > 0);
            }
            if (layout.outputCount > 0) {
                int outputsFull = 0;
                for (int i = 0; i < layout.outputCount; i++) {
                    int slot = layout.outputStart + i;
                    if (slot < 0 || slot >= size) continue;
                    ItemStack st = gte.getStackInSlot(slot);
                    if (st != null && st.stackSize > 0) outputsFull++;
                }
                b.outputBlocked(inputsUsed > 0 && outputsFull >= layout.outputCount);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 被动读取最近（since 之后、且不超过 5 秒前）收到的控制器界面同步。拿不到就是 null（未同步）；
     * 没有 powerSwitch，因此保守地不产生 HEALTHY。维护仓/结构位语义与
     * {@link GtMachineInspector#doesMultiblockNeedMaintenance} 一致。
     */
    private static void readPassiveController(World world, BlockPos3 pos, StationWatch watch, WorldStation live,
                                              MaintenanceObservation.Builder b, long controllerSinceNanos) {
        long since = System.nanoTime() - PASSIVE_SYNC_WINDOW_NANOS;
        if (controllerSinceNanos > since) since = controllerSinceNanos;
        Integer errors;
        try {
            errors = GtMachineInspector.controllerErrors(world, pos, since);
        } catch (Throwable t) {
            return;
        }
        if (errors == null) return;
        b.controllerSynced(true);
        b.controllerErrors(errors);
        BlockPos3 hatchPos = live == null ? null : live.getMaintenanceHatchPos();
        boolean hatchPresent = false;
        boolean hatchPermitted = false;
        if (hatchPos != null) {
            try {
                TileEntity hte = world.getTileEntity(hatchPos.x, hatchPos.y, hatchPos.z);
                hatchPresent = hte instanceof IGregTechTileEntity hgt
                        && hgt.getMetaTileEntity() instanceof MTEHatchMaintenance;
                if (hatchPresent) {
                    hatchPermitted = StorageAccessConfig.get().isMachinePartPermitted(hatchPos);
                }
            } catch (Throwable ignored) {
            }
        }
        b.hatchPresent(hatchPresent);
        b.hatchPermitted(hatchPresent && hatchPermitted);
        boolean confirmed = false;
        if (hatchPresent && hatchPermitted) {
            try {
                confirmed = GtMachineInspector.doesMultiblockNeedMaintenance(world, pos, hatchPos);
            } catch (Throwable ignored) {
            }
        }
        b.maintenanceConfirmed(confirmed);
    }

    /**
     * 把一次显式控制器探测的读数（errorID + GUI powerSwitch + 维护仓判定）合并进浅层观测。
     * 供 S5.1 的探测动作回调使用；P1 只定义接口，不发起探测。
     */
    public static MaintenanceObservation withControllerProbe(MaintenanceObservation base, int errors,
                                                             Boolean powerSwitchOn, Boolean maintenanceConfirmed,
                                                             Boolean hatchPresent, Boolean hatchPermitted) {
        if (base == null) return null;
        return base.toBuilder()
                .controllerSynced(true)
                .controllerErrors(errors)
                .powerSwitchOn(powerSwitchOn)
                .maintenanceConfirmed(maintenanceConfirmed)
                .hatchPresent(hatchPresent)
                .hatchPermitted(hatchPermitted)
                .build();
    }

    // ------------------------------------------------------------------
    //  身份比较
    // ------------------------------------------------------------------

    static Boolean matchesIdentity(StationWatch watch, WorldStation live) {
        if (live == null) return null;
        if (!watch.stationType.isEmpty() && !watch.stationType.equalsIgnoreCase(live.type.name())) return false;
        if (!watch.machineId.isEmpty() && !watch.machineId.equalsIgnoreCase(live.machineId)) return false;
        if (watch.metaTileId >= 0 && watch.metaTileId != live.metaTileId) return false;
        if (watch.tier >= 0 && watch.tier != live.tier) return false;
        return true;
    }

    /**
     * inspectTileEntity 在多方块结构未成型时会返回 null（这是“结构坏了”而不是“被替换”）。
     * 此时只有 metaTileId 可比：同 meta 的 GT 多方块控制器仍算身份一致，让控制器错误位/结构位可以被报告。
     */
    private static Boolean fallbackIdentity(StationWatch watch, TileEntity te) {
        if (te instanceof IGregTechTileEntity gte) {
            try {
                if (gte.getMetaTileEntity() == null) return null;
                if (watch.metaTileId < 0) return null;
                if (gte.getMetaTileID() != watch.metaTileId) return false;
                if ("GT_MULTIBLOCK".equalsIgnoreCase(watch.stationType)) return Boolean.TRUE;
                return null;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return Boolean.FALSE;
    }

    private static void applyTools(MaintenanceObservation.Builder b, ToolAvailability t) {
        b.toolboxInInventory(t.toolboxInInventory);
        b.ductTapeInInventory(t.ductTapeInInventory);
        b.malletInInventory(t.malletInInventory);
        b.toolboxInStorage(t.toolboxInStorage);
        b.ductTapeInStorage(t.ductTapeInStorage);
        b.malletInStorage(t.malletInStorage);
    }
}
