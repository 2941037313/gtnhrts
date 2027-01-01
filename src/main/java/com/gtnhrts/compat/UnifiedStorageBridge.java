package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.projection.StructureLibBridge;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.interaction.click.ClickPrediction;
import com.gtnhrts.interaction.click.ClickReceipts;
import com.gtnhrts.interaction.window.InventoryReturnSync;
import com.gtnhrts.interaction.click.GuiClickDriver;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 覆盖 GTNH 2.9.0 各类大容量存储系统的统一软反射桥接层：
 * <ul>
 *   <li><b>StorageDrawers 储物抽屉</b>（含抽屉控制器/从机去重，防止对单个抽屉重复计数）；</li>
 *   <li><b>GregTech 超级箱 / 量子箱</b>（{@code MTEDigitalChestBase}）&amp;
 *       <b>超级缸、量子缸和 GT++ 各电压等级流体储罐</b>；</li>
 *   <li><b>JABBA 更好的木桶</b>（{@code TileEntityBarrel} 完整多组容量读取）；</li>
 *   <li><b>Applied Energistics 2 (AE2)</b>（ME 驱动器、ME 箱子、ME 接口、ME 终端 / 合成终端，
 *       客户端通过 {@code GuiMEMonitorable} 的 {@code ItemRepo} 读取库存，
 *       并通过官方 {@code PacketInventoryAction} 协议提取物品）。</li>
 * </ul>
 */
public final class UnifiedStorageBridge {
    public static final int MAX_SAFE_READ_COUNT = 10_000_000;

    public static final class StoredEntry {
        public final ItemStack template;
        public final int count;

        public StoredEntry(ItemStack template, int count) {
            this.template = template;
            this.count = count;
        }
    }

    private static final class MethodHolder {
        static final MethodHolder MISSING = new MethodHolder(null);
        final Method method;
        MethodHolder(Method method) { this.method = method; }
    }

    /** EMPTY 也必须有本窗口的实收库存包，尚无包时只能报告 UNSYNCED。 */
    public enum Ae2Status { AVAILABLE, EMPTY, UNSYNCED, UNPOWERED, UNAVAILABLE }

    /** 物品通道中的装液容器与流体通道分开核算。原生 mB 保留 long，用于收发对账。 */
    public record Ae2Snapshot(Ae2Status status, List<StoredEntry> entries, long inventoryRevision,
                              Map<ItemKey, Long> fluids, boolean fluidChannel) {
        public Ae2Snapshot(Ae2Status status, List<StoredEntry> entries, long inventoryRevision) {
            this(status, entries, inventoryRevision, Map.of(), false);
        }

        Ae2Snapshot(Ae2Status status, List<StoredEntry> entries) {
            this(status, entries, 0);
        }

        public Ae2Snapshot {
            entries = List.copyOf(entries);
            fluids = Map.copyOf(fluids);
        }

        /** 已收到数据，可参与稳定观察。AE2 没有末包标志。 */
        public boolean available() {
            return inventoryRevision > 0 && (status == Ae2Status.AVAILABLE || status == Ae2Status.EMPTY);
        }
    }

    private static final ConcurrentHashMap<Class<?>, MethodHolder> SET_TARGET_STACK_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<net.minecraft.item.Item, Boolean> KEEP_UTILITY_FAST_CACHE = new ConcurrentHashMap<>();

    private static volatile boolean gtDigitalInit;
    private static Class<?> clsIGtTile;
    private static Method mGetMetaTe;
    private static Class<?> clsDigitalChest;
    private static Method mGetStoredItemData;
    private static Method mGetLocalName;

    private static volatile boolean jabbaInit;
    private static Class<?> clsJabbaBarrel;
    private static Method mBarrelGetStorage;

    private static volatile boolean ae2Init;
    private static volatile boolean ae2Available;
    private static Class<?> clsTileCableBus;
    private static Class<?> clsTileChest;
    private static Class<?> clsContainerMonitorable;
    private static Class<?> clsGuiItemObject;
    private static Class<?> clsPacketMonitorableAction;
    private static Class<?> clsMonitorableAction;
    private static Constructor<?> ctorPacketMonitorableAction;
    private static Class<?> clsPacketInventoryAction;
    private static Class<?> clsInventoryAction;
    private static Constructor<?> ctorPacketInventoryAction;
    private static boolean packetInvActionThirdLong;
    private static Class<?> clsPacketPickBlock;
    private static Constructor<?> ctorPacketPickBlock;
    private static Class<?> clsGuiCraftAmount;
    private static Object aeNetworkInstance;
    private static Method mAeSendToServer;
    private static Method mGetPart;

    private static volatile boolean baublesInit;
    private static Method mGetBaubles;

    private static volatile boolean aeWirelessInit;
    private static Object aeWirelessRegistry;
    private static Method mIsWirelessTerminal;
    private static Method mGetWirelessTerminalHandler;
    private static Class<?> clsIWirelessTermHandler;
    private static Method mIWirelessGetEncryptionKey;

    private static volatile boolean wctInit;
    private static Object wctNetworkInstance;
    private static Constructor<?> ctorWctPacketOpenGui;
    private static Method mWctSendToServer;

    private UnifiedStorageBridge() {}

    // ========================== StorageDrawers 去重逻辑 ==========================

    /** 若为 StorageDrawers 抽屉控制器 / 从机 TileEntity 则返回 true（防止与单个抽屉重复统计库存！）。 */
    public static boolean isDrawerControllerOrSlave(TileEntity te) {
        if (te == null) return false;
        return StorageDrawerBridge.isControllerOrSlaveClass(te.getClass());
    }

    /**
     * Bug #118：对受限或专用型存储方块（AE2 ME 驱动器、安全终端、样板箱、储物抽屉、木桶、GT 数字箱/数字缸）返回 true，
     * 严禁将它们选作通用背包溢出清仓的目标容器。
     */
    public static boolean isRestrictedNonDepositTile(TileEntity te) {
        if (te == null) return true;
        String n = te.getClass().getName();
        if (StorageDrawerBridge.isDrawerTile(te)
                || FunctionalDrawer.isFluidDrawer(te)
                || StorageDrawerBridge.isDrawerGroup(te)
                || isDrawerControllerOrSlave(te)
                || isJabbaBarrel(te)
                || isGtDigitalChest(te)
                || isGtDigitalTank(te)
                || isStandaloneFluidTank(te)
                || n.contains("PatternChest")
                || n.contains("DecayablesChest")) {
            return true;
        }
        if (n.startsWith("appeng.")) {
            // 仅 AE2 的 ME 终端 / 合成终端（挂载了终端部件的 TileCableBus）可接受通用溢出存入；
            // ME 驱动器（TileDrive）、ME 箱子、ME 安全终端、ME 接口、压印器等必须一律跳过！
            return !n.contains("TileCableBus");
        }
        return false;
    }

    // ========================== GregTech 超级/量子箱与储罐 ==========================

    private static void initGtDigital() {
        if (gtDigitalInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (gtDigitalInit) return;
            try {
                clsIGtTile = Class.forName("gregtech.api.interfaces.tileentity.IGregTechTileEntity");
                mGetMetaTe = clsIGtTile.getMethod("getMetaTileEntity");
                clsDigitalChest = Class.forName("gregtech.common.tileentities.storage.MTEDigitalChestBase");
                mGetStoredItemData = clsDigitalChest.getMethod("getStoredItemData");
                Class<?> clsIMte = Class.forName("gregtech.api.interfaces.metatileentity.IMetaTileEntity");
                mGetLocalName = clsIMte.getMethod("getLocalName");
            } catch (Throwable ignored) {
            } finally {
                gtDigitalInit = true;
            }
        }
    }

    public static boolean isGtDigitalChest(TileEntity te) {
        if (te == null) return false;
        initGtDigital();
        if (clsIGtTile == null || clsDigitalChest == null || !clsIGtTile.isInstance(te)) return false;
        try {
            Object mte = mGetMetaTe.invoke(te);
            return mte != null && clsDigitalChest.isInstance(mte);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isDisposalTank(net.minecraft.world.World world, com.gtnhrts.world.BlockPos3 pos) {
        if (world == null || pos == null || !world.blockExists(pos.x, pos.y, pos.z)) return false;
        TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
        return isGtDigitalTank(tile) || isStandaloneFluidTank(tile);
    }

    public static boolean isGtDigitalTank(TileEntity te) {
        if (te == null) return false;
        initGtDigital();
        if (clsIGtTile == null || mGetMetaTe == null || !clsIGtTile.isInstance(te)) return false;
        try {
            Object mte = mGetMetaTe.invoke(te);
            return mte != null && GtStorageTank.supports(mte.getClass());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getGtDigitalStorageName(TileEntity te) {
        initGtDigital();
        if (clsIGtTile == null || !clsIGtTile.isInstance(te)) return "GT Storage";
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte != null && mGetLocalName != null) {
                Object n = mGetLocalName.invoke(mte);
                if (n instanceof String && !((String) n).isEmpty()) return (String) n;
            }
        } catch (Throwable ignored) {}
        return isGtDigitalTank(te) ? "GT Fluid Tank" : "GT Super Chest";
    }

    /** 从 GT 超级箱 / 量子箱读取高达数百万级的精确物品存储数量。 */
    public static List<StoredEntry> readGtDigitalChest(TileEntity te) {
        if (!isGtDigitalChest(te)) return Collections.emptyList();
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte == null) return Collections.emptyList();
            Class<?> mteCls = mte.getClass();
            List<StoredEntry> out = new ArrayList<>();

            // 主路径：读取 GT5U MTEQuantumChest / MTEDigitalChestBase 内部海量存储计数 + 真实输入/输出槽
            // [FIX-069]：兼容客户端 GUI 同步字段 clientItemCount，且严禁将第 2 号虚拟展示槽（mInventory[2] / getStackDisplaySlot）重复叠加！
            ItemStack mainProto = null;
            long mainTotal = 0L;
            try {
                Method mGetItemStack = GtMachineInspector.ReflectionCache.findMethod(mteCls, "getItemStack");
                Method mGetItemCount = GtMachineInspector.ReflectionCache.findMethod(mteCls, "getItemCount");
                if (mGetItemStack != null && mGetItemCount != null) {
                    Object stObj = mGetItemStack.invoke(mte);
                    Object cntObj = mGetItemCount.invoke(mte);
                    long cnt = (cntObj instanceof Number) ? Math.max(0L, ((Number) cntObj).longValue()) : 0L;
                    if (cnt <= 0L) {
                        cnt = Math.max(0, GtMachineInspector.ReflectionCache.readIntField(mte, "clientItemCount", 0));
                    }
                    if (stObj instanceof ItemStack && ((ItemStack) stObj).getItem() != null) {
                        mainProto = withSize1((ItemStack) stObj);
                        mainTotal = cnt;
                    } else if (cnt > 0L) {
                        mainTotal = cnt;
                    }
                }
            } catch (Throwable ignored) {}

            // 仅统计 mInventory[0]（待吸收输入槽）与 mInventory[1]（真实提取输出槽），彻底排除 mInventory[2]（虚拟展示镜像槽）！
            Object raw = mGetStoredItemData != null ? mGetStoredItemData.invoke(mte) : null;
            if (raw instanceof ItemStack[]) {
                ItemStack[] inv = (ItemStack[]) raw;
                int realSlotLimit = Math.min(2, inv.length);
                for (int i = 0; i < realSlotLimit; i++) {
                    ItemStack slotSt = inv[i];
                    if (slotSt == null || slotSt.getItem() == null || slotSt.stackSize <= 0) continue;
                    ItemStack p1 = withSize1(slotSt);
                    if (mainProto == null) {
                        mainProto = p1;
                        mainTotal += slotSt.stackSize;
                    } else if (ItemStack.areItemStacksEqual(mainProto, p1)) {
                        mainTotal += slotSt.stackSize;
                    } else {
                        out.add(new StoredEntry(p1, Math.min(MAX_SAFE_READ_COUNT, slotSt.stackSize)));
                    }
                }
            } else {
                try {
                    Method mGetExtra = GtMachineInspector.ReflectionCache.findMethod(mteCls, "getExtraItemStack");
                    Object extraObj = mGetExtra != null ? mGetExtra.invoke(mte) : null;
                    if (extraObj instanceof ItemStack) {
                        ItemStack extra = (ItemStack) extraObj;
                        if (extra.getItem() != null && extra.stackSize > 0) {
                            if (mainProto == null) {
                                mainProto = withSize1(extra);
                                mainTotal += extra.stackSize;
                            } else if (ItemStack.areItemStacksEqual(mainProto, withSize1(extra))) {
                                mainTotal += extra.stackSize;
                            } else {
                                out.add(new StoredEntry(withSize1(extra), extra.stackSize));
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }

            if (mainProto != null && mainTotal > 0L) {
                out.add(0, new StoredEntry(mainProto, (int) Math.min(MAX_SAFE_READ_COUNT, mainTotal)));
                return out;
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static ItemStack withSize1(ItemStack st) {
        ItemStack c = st.copy();
        c.stackSize = 1;
        return c;
    }

    /** 空罐是可用的基线，未同步或读取失败的罐不能当作空罐。 */
    public record TankReading(boolean known, FluidStack contents) {
        private static final TankReading UNKNOWN = new TankReading(false, null);
        private static final TankReading EMPTY = new TankReading(true, null);
        private static TankReading of(FluidStack value) {
            if (value == null || value.amount == 0) return EMPTY;
            if (value.amount < 0 || value.getFluid() == null) return UNKNOWN;
            return new TankReading(true, value.copy());
        }
    }

    /** GT++ 分级储罐与数字储罐并非同一实现，必须在实际类型上查找取液方法。 */
    static TankReading readGtContents(Object machine) {
        if (machine == null) return TankReading.UNKNOWN;
        try {
            boolean queried = false;
            for (String name : new String[]{"getDrainableStack", "getFillableStack", "getFluid"}) {
                Method getter = GtMachineInspector.ReflectionCache.findMethod(machine.getClass(), name);
                if (getter == null || !FluidStack.class.isAssignableFrom(getter.getReturnType())) continue;
                var read = TankReading.of((FluidStack) getter.invoke(machine));
                if (!read.known() || read.contents() != null) return read;
                queried = true;
            }
            return queried ? TankReading.EMPTY : TankReading.UNKNOWN;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return TankReading.UNKNOWN;
        }
    }

    public static FluidStack readGtDigitalTank(TileEntity te) {
        return isGtDigitalTank(te) ? readTank(te).contents() : null;
    }

    /**
     * 纯 Java 无头可测的独立流体储罐类名白名单策略（零 Minecraft 类依赖，FIX-069）：
     * 只接入已知的独立罐体（Extra Utilities、BuildCraft、Iron Tanks、Ender IO），
     * 100% 排除一切加工机器、锅炉、发电机与流体管道！
     */
    public static final class StandaloneFluidTankPolicy {
        private StandaloneFluidTankPolicy() {}

        public static boolean isStandaloneFluidTankClass(String clsName) {
            return "com.rwtema.extrautils.tileentity.TileEntityDrum".equals(clsName)
                    || isBuildCraftColumnTankClass(clsName)
                    || isEnderIoTankClass(clsName);
        }

        public static boolean isBuildCraftColumnTankClass(String clsName) {
            return "buildcraft.factory.TileTank".equals(clsName)
                    || "com.indemnity83.irontank.tile.TileIronTank".equals(clsName);
        }

        public static boolean fitsExistingFluid(int stored, int capacity, int incoming) {
            return stored > 0 && incoming > 0 && (long) stored + incoming <= capacity;
        }

        public static boolean isEnderIoTankClass(String clsName) {
            return "crazypants.enderio.machine.tank.TileTank".equals(clsName);
        }
    }

    /** 判断 {@code te} 是否为支持手持流体容器世界右键存取液的纯独立流体储罐（铁桶鼓或 BC 储罐，FIX-069）。 */
    public static boolean isStandaloneFluidTank(TileEntity te) {
        return te != null && StandaloneFluidTankPolicy.isStandaloneFluidTankClass(te.getClass().getName());
    }

    /**
     * 读取纯独立流体储罐（{@code TileEntityDrum} 或 {@code TileTank}）当前同步到客户端的精确流体栈（FIX-069）。
     * 对 BuildCraft {@code TileTank} 优先读取本单格私有 {@code tank} 字段，防止竖向叠放的多节储罐柱通过 {@code getTankInfo} 重复累加。
     */
    public static FluidStack readStandaloneFluidTank(TileEntity te) {
        return isStandaloneFluidTank(te) ? readTank(te).contents() : null;
    }

    public static TankReading readTank(TileEntity te) {
        if (te == null || te.isInvalid()) return TankReading.UNKNOWN;
        try {
            if (isGtDigitalTank(te)) {
                // GT 在客户端为代理窗口新建一台临时机器。世界里的方块没有收到这次液量同步。
                var mc = Minecraft.getMinecraft();
                var open = mc == null || mc.thePlayer == null ? null : mc.thePlayer.openContainer;
                if (te == com.gtnhrts.world.RemoteMteGuiProbe.actionTile(open)) {
                    var handlers = com.gtnhrts.production.execution.gui.FluidGuiHelper.findFluidHandlers(open);
                    if (handlers.size() != 1) return TankReading.UNKNOWN;
                    var fluid = handlers.get(0).getValue();
                    if ((fluid == null || fluid.amount == 0)
                            && !com.gtnhrts.interaction.window.ChestWindowSync.received(open)) return TankReading.UNKNOWN;
                    return TankReading.of(fluid);
                }
                return readGtContents(mGetMetaTe.invoke(te));
            }
            if (!isStandaloneFluidTank(te)) return TankReading.UNKNOWN;
            String cls = te.getClass().getName();
            Field f = findFieldInHierarchy(te.getClass(), "tank");
            if (f != null && f.get(te) instanceof net.minecraftforge.fluids.IFluidTank tank)
                return TankReading.of(tank.getFluid());
            // 叠放的 BC 储罐只读本格。其它罐必须能确定只有一个物理液位。
            if (!StandaloneFluidTankPolicy.isBuildCraftColumnTankClass(cls)
                    && te instanceof net.minecraftforge.fluids.IFluidHandler handler) {
                var infos = handler.getTankInfo(net.minecraftforge.common.util.ForgeDirection.UP);
                if (infos != null && infos.length == 1 && infos[0] != null)
                    return TankReading.of(infos[0].fluid);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        return TankReading.UNKNOWN;
    }

    /** 普通回存优先同种液体。空罐仅允许显式授权，始终排除虚空模式。 */
    public static boolean canReturnFluid(TileEntity tile, FluidStack contents) {
        return canReturnFluid(tile, contents, com.gtnhrts.RtsConfig.useEmptyFluidTanks);
    }

    /** 显式指定的进料罐允许首次注入空罐，仍核对容量、同种液体和虚空模式。 */
    public static boolean canReturnFluid(TileEntity tile, FluidStack contents, boolean acceptEmpty) {
        if (contents == null || contents.getFluid() == null || contents.amount <= 0) return false;
        var reading = readTank(tile);
        if (!reading.known()) return false;
        var current = reading.contents();
        if (current == null ? !acceptEmpty : !current.isFluidEqual(contents)) return false;
        int capacity = safeTankCapacity(tile);
        return current == null ? capacity >= contents.amount
                : StandaloneFluidTankPolicy.fitsExistingFluid(current.amount, capacity, contents.amount);
    }

    /** 0 表示不能核实物理容量或已开启销毁，不代表储罐已满。 */
    public static int safeTankCapacity(TileEntity tile) {
        if (tile == null || tile.isInvalid()) return 0;
        try {
            if (isGtDigitalTank(tile)) return GtStorageTank.storageCapacity(tile);
            if (!isStandaloneFluidTank(tile)) return 0;
            if (StandaloneFluidTankPolicy.isEnderIoTankClass(tile.getClass().getName())) {
                Object mode = tile.getClass().getMethod("getVoidMode").invoke(tile);
                if (!(mode instanceof Enum<?> value) || !"NEVER".equals(value.name())) return 0;
            }
            Field field = findFieldInHierarchy(tile.getClass(), "tank");
            return field != null && field.get(tile) instanceof net.minecraftforge.fluids.IFluidTank tank
                    ? Math.max(0, tank.getCapacity()) : 0;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return 0;
        }
    }

    private static Field findFieldInHierarchy(Class<?> cls, String name) {
        for (Class<?> cur = cls; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        return null;
    }

    // ========================== JABBA 更好的木桶 ==========================

    private static void initJabba() {
        if (jabbaInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (jabbaInit) return;
            try {
                clsJabbaBarrel = Class.forName("mcp.mobius.betterbarrels.common.blocks.TileEntityBarrel");
                mBarrelGetStorage = clsJabbaBarrel.getMethod("getStorage");
            } catch (Throwable ignored) {
            } finally {
                jabbaInit = true;
            }
        }
    }

    public static boolean isJabbaBarrel(TileEntity te) {
        if (te == null) return false;
        initJabba();
        return clsJabbaBarrel != null && clsJabbaBarrel.isInstance(te);
    }

    /** 从 JABBA 木桶读取完整的多组物品与真实数量（不受 64 上限截断）。 */
    public static StoredEntry readJabbaBarrel(TileEntity te) {
        return readJabbaBarrel(te, false);
    }

    public static int barrelCells(TileEntity tile, ItemStack cell) {
        var entry = readJabbaBarrel(tile, true);
        return entry == null ? -1 : com.gtnhrts.interaction.click.ClickPrediction.sameKind(cell, entry.template)
                ? entry.count : 0;
    }

    private static StoredEntry readJabbaBarrel(TileEntity te, boolean includeEmpty) {
        if (!isJabbaBarrel(te)) return null;
        try {
            Object storage = mBarrelGetStorage.invoke(te);
            if (storage == null) return null;
            Class<?> stCls = storage.getClass();
            Method mGetItem = GtMachineInspector.ReflectionCache.findMethod(stCls, "getItem");
            Method mGetAmount = GtMachineInspector.ReflectionCache.findMethod(stCls, "getAmount");
            if (mGetItem == null || mGetAmount == null) return null;
            ItemStack proto = (ItemStack) mGetItem.invoke(storage);
            int amount = (Integer) mGetAmount.invoke(storage);
            if (amount == 0 && includeEmpty) return new StoredEntry(null, 0);
            if (proto != null && proto.getItem() != null && amount > 0) {
                ItemStack single = proto.copy();
                single.stackSize = 1;
                return new StoredEntry(single, Math.min(MAX_SAFE_READ_COUNT, amount));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 桶的虚空升级会吞掉溢出部分，自动归仓只使用能确认剩余空间的普通桶。 */
    public static int jabbaSpace(TileEntity te) {
        if (!isJabbaBarrel(te)) return 0;
        try {
            Object store = mBarrelGetStorage.invoke(te);
            Class<?> api = mBarrelGetStorage.getReturnType();
            if ((boolean) api.getMethod("isVoid").invoke(store)
                    || (boolean) api.getMethod("isCreative").invoke(store)) return 0;
            int max = (int) api.getMethod("getMaxStoredCount").invoke(store);
            int count = (int) api.getMethod("getAmount").invoke(store);
            return count > 0 && max > count ? max - count : 0;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return 0;
        }
    }

    public static Boolean jabbaReverseClick() {
        try {
            return Class.forName("mcp.mobius.betterbarrels.BetterBarrels")
                    .getField("reverseBehaviourClickLeft").getBoolean(null);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    // ========================== 应用能源 2 (AE2) ==========================

    private static void initAe2() {
        if (ae2Init) return;
        synchronized (UnifiedStorageBridge.class) {
            if (ae2Init) return;
            try {
                clsTileCableBus = Class.forName("appeng.tile.networking.TileCableBus");
                mGetPart = clsTileCableBus.getMethod("getPart", ForgeDirection.class);
                clsTileChest = Class.forName("appeng.tile.storage.TileChest");
                clsContainerMonitorable = Class.forName("appeng.container.implementations.ContainerMEMonitorable");
                try {
                    clsGuiItemObject = Class.forName("appeng.api.implementations.guiobjects.IGuiItemObject");
                } catch (ClassNotFoundException ignored) {}
                try {
                    clsPacketMonitorableAction = Class.forName("appeng.core.sync.packets.PacketMonitorableAction");
                    clsMonitorableAction = Class.forName("appeng.helpers.MonitorableAction");
                    ctorPacketMonitorableAction = clsPacketMonitorableAction.getConstructor(clsMonitorableAction, int.class);
                } catch (Throwable ignored) {}
                try {
                    clsPacketPickBlock = Class.forName("appeng.core.sync.packets.PacketPickBlock");
                    ctorPacketPickBlock = clsPacketPickBlock.getConstructor(ItemStack.class);
                } catch (Throwable ignored) {}
                try {
                    clsGuiCraftAmount = Class.forName("appeng.client.gui.implementations.GuiCraftAmount");
                } catch (Throwable ignored) {}
                try {
                    clsPacketInventoryAction = Class.forName("appeng.core.sync.packets.PacketInventoryAction");
                    clsInventoryAction = Class.forName("appeng.helpers.InventoryAction");
                    for (Constructor<?> c : clsPacketInventoryAction.getConstructors()) {
                        Class<?>[] pt = c.getParameterTypes();
                        if (pt.length == 3 && pt[0] == clsInventoryAction && pt[1] == int.class
                                && (pt[2] == long.class || pt[2] == int.class)) {
                            ctorPacketInventoryAction = c;
                            packetInvActionThirdLong = (pt[2] == long.class);
                            break;
                        }
                    }
                } catch (Throwable ignored) {}
                try {
                    Class<?> netHandlerCls = Class.forName("appeng.core.sync.network.NetworkHandler");
                    aeNetworkInstance = netHandlerCls.getField("instance").get(null);
                    Class<?> aePacketCls = Class.forName("appeng.core.sync.AppEngPacket");
                    mAeSendToServer = netHandlerCls.getMethod("sendToServer", aePacketCls);
                } catch (Throwable ignored) {}
                ae2Available = true;
            } catch (Throwable ignored) {
                ae2Available = false;
            } finally {
                ae2Init = true;
            }
        }
    }

    private static void initBaubles() {
        if (baublesInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (baublesInit) return;
            try {
                Class<?> baublesApiCls = Class.forName("baubles.api.BaublesApi");
                mGetBaubles = baublesApiCls.getMethod("getBaubles", net.minecraft.entity.player.EntityPlayer.class);
            } catch (Throwable ignored) {
                mGetBaubles = null;
            } finally {
                baublesInit = true;
            }
        }
    }

    private static void initAeWireless() {
        if (aeWirelessInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (aeWirelessInit) return;
            try {
                Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
                Object api = aeApiCls.getMethod("instance").invoke(null);
                Object regs = api.getClass().getMethod("registries").invoke(api);
                aeWirelessRegistry = regs.getClass().getMethod("wireless").invoke(regs);
                if (aeWirelessRegistry != null) {
                    mIsWirelessTerminal = aeWirelessRegistry.getClass().getMethod("isWirelessTerminal", ItemStack.class);
                    mGetWirelessTerminalHandler = aeWirelessRegistry.getClass().getMethod("getWirelessTerminalHandler", ItemStack.class);
                }
            } catch (Throwable ignored) {}
            try {
                clsIWirelessTermHandler = Class.forName("appeng.api.features.IWirelessTermHandler");
                mIWirelessGetEncryptionKey = clsIWirelessTermHandler.getMethod("getEncryptionKey", ItemStack.class);
            } catch (Throwable ignored) {}
            aeWirelessInit = true;
        }
    }

    private static void initWct() {
        if (wctInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (wctInit) return;
            try {
                Class<?> pktCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.packets.PacketOpenGui");
                Class<?> baseCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.WCTPacket");
                Class<?> netCls = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.network.NetworkHandler");
                wctNetworkInstance = netCls.getField("instance").get(null);
                ctorWctPacketOpenGui = pktCls.getConstructor(int.class);
                mWctSendToServer = netCls.getMethod("sendToServer", baseCls);
            } catch (Throwable ignored) {
                wctNetworkInstance = null;
            } finally {
                wctInit = true;
            }
        }
    }

    public static boolean isAe2Available() {
        initAe2();
        return ae2Available;
    }

    /** 若 {@code stack} 属于常驻随身工具（AE2 无线终端、治疗之斧、GT/IC2 工具箱、全息投影仪或任意背包/袋子），则返回 true。 */
    public static boolean isKeepUtilityItem(ItemStack stack) {
        if (stack == null || stack.getItem() == null) return false;
        if (StructureLibBridge.isHologramProjector(stack)) return true;
        if (BackpackStorageBridge.isAnyBackpackItem(stack)) return true;
        net.minecraft.item.Item item = stack.getItem();
        Boolean cached = KEEP_UTILITY_FAST_CACHE.get(item);
        if (cached != null) return cached;
        String cls = item.getClass().getName().toLowerCase(java.util.Locale.ROOT);
        String reg = ItemKeyAdapter.getCachedRegistryId(item).toLowerCase(java.util.Locale.ROOT);
        boolean match = cls.contains("wirelessterminal") || cls.contains("wirelesscraftingterminal")
                || cls.contains("wirelessultraterminal")
                || cls.contains("itemhealingaxe") || cls.contains("itemgttoolbox") || cls.contains("itemtoolbox")
                || reg.contains("wirelessterminal") || reg.contains("defoliageaxe")
                || reg.contains("gt.toolbox") || reg.contains("gt.item_toolbox") || reg.contains("itemtoolbox");
        KEEP_UTILITY_FAST_CACHE.putIfAbsent(item, match);
        return match;
    }

    /**
     * 在玩家主物品栏（{@code 0..35}）中查找第一个已绑定的 AE2 无线终端。
     * 若主物品栏中未携带则返回 {@code -1}（如需检查 Baubles 栏位请调用 {@link #hasLinkedWirelessTerminal}！）。
     */
    public static int findLinkedWirelessTerminalSlot(net.minecraft.entity.player.EntityPlayer player) {
        if (player == null || player.inventory == null || player.inventory.mainInventory == null) return -1;
        initAe2();
        if (!ae2Available) return -1;
        int first = -1;
        for (int i = 0; i < player.inventory.mainInventory.length; i++) {
            ItemStack st = player.inventory.mainInventory[i];
            if (!isLinkedWirelessTerminal(st)) continue;
            if (isWirelessCraftingTerminal(st)) return i;
            if (first < 0) first = i;
        }
        return first;
    }

    private static boolean isWct(ItemStack stack) {
        return stack != null && stack.getItem() != null && stack.getItem().getClass().getName().equals(
                "net.p455w0rd.wirelesscraftingterminal.items.ItemWirelessCraftingTerminal");
    }

    public static boolean isWirelessCraftingTerminal(ItemStack stack) {
        if (isWct(stack)) return true;
        if (stack == null || stack.getItem() == null || !stack.getItem().getClass().getName().equals(
                "com.glodblock.github.common.item.ItemWirelessUltraTerminal")) return false;
        try {
            Object mode = stack.getItem().getClass().getMethod("getMode", ItemStack.class).invoke(null, stack);
            return mode instanceof Enum<?> value && "CRAFTING".equals(value.name());
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** AE2FC's normal terminal hotkey, keeping the player's current mode. */
    private static boolean openWornUltraTerminal() {
        try {
            Class<?> mode = Class.forName("com.glodblock.github.util.UltraTerminalModes");
            Object packet = Class.forName("com.glodblock.github.network.CPacketSwitchGuis")
                    .getConstructor(mode, boolean.class).newInstance(null, true);
            Object proxy = Class.forName("com.glodblock.github.FluidCraft").getField("proxy").get(null);
            Object network = proxy.getClass().getField("netHandler").get(proxy);
            network.getClass().getMethod("sendToServer", cpw.mods.fml.common.network.simpleimpl.IMessage.class)
                    .invoke(network, packet);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 查找穿戴在 Baubles 饰品槽位中的已绑定 AE2 / WCT / AE2FC 无线终端（对齐 AE2 PlayerInventoryUtil 逻辑！）。 */
    public static ItemStack findLinkedWirelessTerminalInBaubles(net.minecraft.entity.player.EntityPlayer player) {
        if (player == null) return null;
        initAe2();
        if (!ae2Available) return null;
        initBaubles();
        if (mGetBaubles == null) return null;
        try {
            Object invObj = mGetBaubles.invoke(null, player);
            if (invObj instanceof net.minecraft.inventory.IInventory) {
                net.minecraft.inventory.IInventory baubles = (net.minecraft.inventory.IInventory) invObj;
                int sz = baubles.getSizeInventory();
                ItemStack first = null;
                for (int i = 0; i < sz; i++) {
                    ItemStack st = baubles.getStackInSlot(i);
                    if (!isLinkedWirelessTerminal(st)) continue;
                    if (isWirelessCraftingTerminal(st)) return st;
                    if (first == null) first = st;
                }
                return first;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** 若玩家在主物品栏或 Baubles 饰品栏中携带了已绑定的 AE2 无线终端，则返回 true！ */
    public static boolean hasLinkedWirelessTerminal(net.minecraft.entity.player.EntityPlayer player) {
        return findLinkedWirelessTerminalSlot(player) >= 0
                || findLinkedWirelessTerminalInBaubles(player) != null;
    }

    /** 取方块可以直接读取饰品，归仓需要能打开物品界面。普通无线终端须能从背包右键使用。 */
    public static boolean canOpenWirelessStorage(net.minecraft.entity.player.EntityPlayer player) {
        return findLinkedWirelessTerminalSlot(player) >= 0
                || isWirelessCraftingTerminal(findLinkedWirelessTerminalInBaubles(player));
    }

    /** 优先使用已佩戴的无线合成终端，然后在主背包中寻找可打开的终端。 */
    public static ItemStack findLinkedWirelessTerminalStack(net.minecraft.entity.player.EntityPlayer player) {
        ItemStack bauble = findLinkedWirelessTerminalInBaubles(player);
        if (isWirelessCraftingTerminal(bauble)) return bauble;
        int slot = findLinkedWirelessTerminalSlot(player);
        return (slot >= 0 && player != null && player.inventory != null)
                ? player.inventory.mainInventory[slot]
                : bauble;
    }

    public static boolean isLinkedWirelessTerminal(ItemStack stack) {
        return wirelessLinkIdentity(stack) != null;
    }

    /** 仅供客户端运行时比较。不要写入日志或持久化缓存。 */
    public static Object wirelessLinkIdentity(ItemStack stack) {
        if (stack == null || stack.stackSize <= 0 || stack.getItem() == null) return null;
        initAeWireless();
        if (aeWirelessRegistry != null && mIsWirelessTerminal != null && mGetWirelessTerminalHandler != null) {
            try {
                boolean isW = (Boolean) mIsWirelessTerminal.invoke(aeWirelessRegistry, stack);
                if (isW) {
                    Object handler = mGetWirelessTerminalHandler.invoke(aeWirelessRegistry, stack);
                    if (handler != null) {
                        Method mGetKey = (clsIWirelessTermHandler != null && clsIWirelessTermHandler.isInstance(handler))
                                ? mIWirelessGetEncryptionKey
                                : GtMachineInspector.ReflectionCache.findMethod(handler.getClass(), "getEncryptionKey", ItemStack.class);
                        if (mGetKey != null) {
                            String key = (String) mGetKey.invoke(handler, stack);
                            if (key != null && !key.isEmpty()) return Ae2TerminalLocation.link(key);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (clsIWirelessTermHandler != null && mIWirelessGetEncryptionKey != null
                && clsIWirelessTermHandler.isInstance(stack.getItem())) {
            try {
                String key = (String) mIWirelessGetEncryptionKey.invoke(stack.getItem(), stack);
                return Ae2TerminalLocation.link(key);
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static String wirelessCacheTag(Object identity) {
        return Ae2TerminalLocation.cacheTag(identity);
    }

    public static Object openedWirelessLink(Container open) {
        if (!isAe2MonitorableContainer(open) || clsGuiItemObject == null) return null;
        try {
            Object target = clsContainerMonitorable.getMethod("getTarget").invoke(open);
            if (!clsGuiItemObject.isInstance(target)) return null;
            return wirelessLinkIdentity((ItemStack) clsGuiItemObject.getMethod("getItemStack").invoke(target));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * 纯客户端调用 GTNH 2.9.0 官方 AE2 {@code PacketPickBlock}：通过玩家已绑定的无线终端（无论在物品栏还是 Baubles 中！）
     * 直接从 ME 网络拉取最多整组 {@code prototype} 到玩家快捷栏，全程零开 GUI、零走位！
     */
    public static boolean sendAe2PickBlock(ItemStack prototype) {
        if (prototype == null || prototype.getItem() == null) return false;
        initAe2();
        if (!ae2Available || ctorPacketPickBlock == null || aeNetworkInstance == null || mAeSendToServer == null) {
            return false;
        }
        try {
            ItemStack single = prototype.copy();
            single.stackSize = 1;
            Object pkt = ctorPacketPickBlock.newInstance(single);
            mAeSendToServer.invoke(aeNetworkInstance, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 PacketPickBlock failed: {}", t.toString());
            return false;
        }
    }

    public static boolean isAe2PickBlockSupported() {
        initAe2();
        return ae2Available && ctorPacketPickBlock != null && aeNetworkInstance != null && mAeSendToServer != null;
    }

    public static boolean isAe2CraftAmountScreen(GuiScreen screen) {
        if (screen == null) return false;
        initAe2();
        if (clsGuiCraftAmount != null && clsGuiCraftAmount.isInstance(screen)) return true;
        return screen.getClass().getName().contains("GuiCraftAmount");
    }

    /** Still waiting for inventory synchronization. No open attempt was made. */
    public static final int WIRELESS_WAIT_SYNC = -2;

    /**
     * 使用 100% 合规的原版 {@code sendUseItem} 右键（或在穿戴于 Baubles 时调用 WCT 官方 {@code PacketOpenGui}）打开玩家已绑定的 AE2 无线终端。
     * 若已发送打开请求则返回 {@code 1}；若刚交换到快捷栏（需等待 2 tick 后再使用）则返回 {@code 0}；若未找到终端则返回 {@code -1}。等待同步时返回 {@link #WIRELESS_WAIT_SYNC}。
     */
    public static int tryOpenPlayerWirelessTerminal(Minecraft mc) {
        return tryOpenPlayerWirelessTerminal(mc, -1);
    }

    public static int tryOpenPlayerWirelessTerminal(Minecraft mc, int reservedSlot) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return -1;
        if (ClickReceipts.live().unsettled() || InventoryReturnSync.waitingToOpen(mc.thePlayer)
                || mc.thePlayer.inventory.getItemStack() != null) return WIRELESS_WAIT_SYNC;
        ItemStack worn = findLinkedWirelessTerminalInBaubles(mc.thePlayer);
        if (isWirelessCraftingTerminal(worn)
                && (isWct(worn) ? trySendWctOpenGuiPacket() : openWornUltraTerminal())) return 1;
        int slot = findLinkedWirelessTerminalSlot(mc.thePlayer);
        if (slot < 0 || slot == reservedSlot) return -1;
        if (slot >= 9) {
            if (InventoryReturnSync.waiting(mc.thePlayer)) return WIRELESS_WAIT_SYNC;
            int targetHotbar = reservedSlot == 8 ? 7 : 8;
            for (int i = 8; i >= 0; i--) {
                if (i != reservedSlot && mc.thePlayer.inventory.mainInventory[i] == null) {
                    targetHotbar = i;
                    break;
                }
            }
            HeadlessContainerHelper.swapMainInventoryToHotbar(mc, slot, targetHotbar);
            return 0;
        }
        mc.thePlayer.inventory.currentItem = slot;
        mc.playerController.updateController();
        ItemStack held = mc.thePlayer.inventory.mainInventory[slot];
        if (held == null) return -1;
        mc.playerController.sendUseItem(mc.thePlayer, mc.theWorld, held);
        return 1;
    }

    private static boolean trySendWctOpenGuiPacket() {
        initWct();
        if (wctNetworkInstance == null || ctorWctPacketOpenGui == null || mWctSendToServer == null) {
            return false;
        }
        try {
            Object pkt = ctorWctPacketOpenGui.newInstance(0);
            mWctSendToServer.invoke(wctNetworkInstance, pkt);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 若 {@code te} 是可交互的 AE2 存储访问点（ME 终端 / 合成终端 / ME 箱子），则返回 true。 */
    public static boolean isAe2TerminalOrChest(TileEntity te) {
        if (te == null) return false;
        initAe2();
        if (!ae2Available) return false;
        if (clsTileChest != null && clsTileChest.isInstance(te)) return true;
        if (clsTileCableBus != null && clsTileCableBus.isInstance(te)) {
            return findTerminalPartDirection(te) != null;
        }
        return false;
    }

    /** 返回挂载在 AE2 线缆总线（CableBus）上的终端 / 合成终端所在的 ForgeDirection 朝向；若无则返回 null。 */
    public static ForgeDirection findTerminalPartDirection(TileEntity te) {
        return terminalDirection(te, false);
    }

    public static boolean isAe2CraftingTerminal(TileEntity te) {
        return terminalDirection(te, true) != null;
    }

    private static ForgeDirection terminalDirection(TileEntity te, boolean craftingOnly) {
        if (te == null) return null;
        initAe2();
        if (!ae2Available || clsTileCableBus == null || !clsTileCableBus.isInstance(te)) return null;
        try {
            ForgeDirection fallback = null;
            for (ForgeDirection dir : ForgeDirection.VALID_DIRECTIONS) {
                Object part = mGetPart.invoke(te, dir);
                if (part == null) continue;
                String cn = part.getClass().getName();
                if (cn.equals("appeng.parts.reporting.PartCraftingTerminal")) return dir;
                if (!craftingOnly && fallback == null && (cn.contains("PartTerminal")
                        || cn.contains("PartPatternTerminal") || cn.contains("PartFluidTerminal")
                        || cn.startsWith("com.glodblock.github.common.parts.PartFluidPatternTerminal"))) {
                    fallback = dir;
                }
            }
            return fallback;
        } catch (Throwable ignored) {}
        return null;
    }

    /** AE2 tries valid equipment, booster and view-cell slots before it shifts an item into ME storage. */
    public static boolean canShiftToMeNetwork(Container open, ItemStack stack) {
        if (!isAe2MonitorableContainer(open) || stack == null || isLinkedWirelessTerminal(stack)) return false;
        try {
            if (!Ae2Repository.itemsEnabled(Minecraft.getMinecraft(), open)) return false;
            Method destinations = clsContainerMonitorable.getMethod("getValidDestinationSlots", boolean.class, ItemStack.class);
            Object slots = destinations.invoke(open, true, stack);
            return slots instanceof List<?> list && list.isEmpty();
        } catch (NoSuchMethodException legacy) {
            // Older terminals lack this query. Do not risk shifting into a physical slot.
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * AEBaseContainer.doAction selects every slot of the same concrete class as getSlot(slot).
     * Match the terminal's clear button, never a matrix index, result slot or ME list entry.
     */
    static int craftingRegionSlot(Container open, java.util.function.Predicate<ItemStack> canStore) {
        int matrix = 0, source = -1;
        for (int i = 0; i < open.inventorySlots.size(); i++) {
            Slot slot = open.inventorySlots.get(i);
            if (!"appeng.container.slot.SlotCraftingMatrix".equals(slot.getClass().getName())) continue;
            if (slot.slotNumber != i || ++matrix > 9) return -1;
            if (!slot.getHasStack()) continue;
            // MOVE_REGION uses shift transfer. Reject the entire region if even one item could
            // go into an auxiliary slot (e.g. a view cell or a wireless upgrade) instead of ME.
            if (!canStore.test(slot.getStack())) return -1;
            if (source < 0) source = i;
        }
        return matrix == 9 ? source : -1;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean clearAe2CraftingGrid(Container open) {
        if (!isAe2MonitorableContainer(open) || clsInventoryAction == null || open.windowId <= 0) return false;
        try {
            int source = craftingRegionSlot(open, stack -> canShiftToMeNetwork(open, stack));
            if (source < 0) return false;
            Object action = Enum.valueOf((Class<Enum>) clsInventoryAction, "MOVE_REGION");
            String type = open.getClass().getName();
            if ("net.p455w0rd.wirelesscraftingterminal.common.container.ContainerWirelessCraftingTerminal".equals(type)) {
                initWct();
                if (wctNetworkInstance == null || mWctSendToServer == null) return false;
                Object packet = Class.forName("net.p455w0rd.wirelesscraftingterminal.core.sync.packets.PacketInventoryAction")
                        .getConstructor(clsInventoryAction, int.class, long.class).newInstance(action, source, 0L);
                mWctSendToServer.invoke(wctNetworkInstance, packet);
            } else {
                if (!"appeng.container.implementations.ContainerCraftingTerm".equals(type)
                        || ctorPacketInventoryAction == null || aeNetworkInstance == null || mAeSendToServer == null)
                    return false;
                Object packet = packetInvActionThirdLong ? ctorPacketInventoryAction.newInstance(action, source, 0L)
                        : ctorPacketInventoryAction.newInstance(action, source, 0);
                mAeSendToServer.invoke(aeNetworkInstance, packet);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 grid clear unavailable: {}", incompatible.toString());
            return false;
        }
    }

    /** AE2 native Shift goes straight into inventory. For a tail use bounded CRAFT_ITEM
     * requests, which AE2 merges on the hand before the player puts the stack away. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean craftBatch(Container open, Slot result, int batches, boolean shift) {
        if (batches <= 0 || batches > 64 || !isAe2MonitorableContainer(open) || result == null
                || !"appeng.container.slot.SlotCraftingTerm".equals(result.getClass().getName())
                || result.slotNumber < 0 || result.slotNumber >= open.inventorySlots.size()
                || open.inventorySlots.get(result.slotNumber) != result
                || ctorPacketInventoryAction == null || clsInventoryAction == null
                || aeNetworkInstance == null || mAeSendToServer == null) return false;
        try {
            Object action = Enum.valueOf((Class<Enum>) clsInventoryAction, shift ? "CRAFT_SHIFT" : "CRAFT_ITEM");
            for (int i = 0; i < (shift ? 1 : batches); i++) {
                Object packet = packetInvActionThirdLong
                        ? ctorPacketInventoryAction.newInstance(action, result.slotNumber, 0L)
                        : ctorPacketInventoryAction.newInstance(action, result.slotNumber, 0);
                mAeSendToServer.invoke(aeNetworkInstance, packet);
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 craft failed: {}", ex.toString());
            return false;
        }
    }

    public static boolean isAe2MonitorableContainer(Container open) {
        if (open == null) return false;
        initAe2();
        return ae2Available && clsContainerMonitorable != null && clsContainerMonitorable.isInstance(open);
    }

    /** 只接受实际窗口绑定的终端。保留 lookedAt 参数兼容旧调用者，准星不能证明库存归属。 */
    public static BlockPos3 openedTerminal(Minecraft mc, Container open, BlockPos3 lookedAt) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null || mc.thePlayer.openContainer != open
                || !isAe2MonitorableContainer(open) || open.windowId <= 0) return null;
        try {
            BlockPos3 attached = Ae2Repository.attached(mc, open);
            Object link = attached == null ? openedWirelessLink(open) : null;
            Object selected = link == null ? null : wirelessLinkIdentity(findLinkedWirelessTerminalStack(mc.thePlayer));
            return Ae2TerminalLocation.resolve(attached, link, selected);
        } catch (RuntimeException | LinkageError incompatible) {
            return null;
        }
    }

    private static Method findSetTargetStackMethod(Class<?> containerCls) {
        MethodHolder cached = SET_TARGET_STACK_CACHE.get(containerCls);
        if (cached != null) return cached.method;
        Method resolved = null;
        try {
            for (Method m : containerCls.getMethods()) {
                if ("setTargetStack".equals(m.getName()) && m.getParameterTypes().length == 1) {
                    m.setAccessible(true);
                    resolved = m;
                    break;
                }
            }
        } catch (Throwable ignored) {}
        SET_TARGET_STACK_CACHE.putIfAbsent(containerCls, resolved != null ? new MethodHolder(resolved) : MethodHolder.MISSING);
        return resolved;
    }

    /** Some client containers expose their grid. Do not open a network connection to identify one. */
    public static Object clientGrid(Container open) {
        try {
            Object node = open.getClass().getMethod("getNetworkNode").invoke(open);
            return node == null ? null : node.getClass().getMethod("getGrid").invoke(node);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** 仅由库存包在原生 postUpdate 成功后调用。收到空包也属于一次有效的同步事件。 */
    public static void onAe2InventoryApplied(GuiContainer gui) {
        Minecraft mc = Minecraft.getMinecraft();
        if (gui == null || mc == null || mc.thePlayer == null || gui.inventorySlots == null
                || mc.thePlayer.openContainer != gui.inventorySlots || gui.inventorySlots.windowId <= 0) return;
        try {
            if (Ae2Repository.active(mc, gui.inventorySlots) == gui) Ae2Repository.applied(gui);
        } catch (RuntimeException | LinkageError incompatible) {
            // 旁路读取失败不能干扰原生终端操作。
        }
    }

    public static Ae2Snapshot readAe2Snapshot(Minecraft mc, Container open) {
        if (isAe2MonitorableContainer(open)) {
            try {
                return Ae2Repository.read(mc, open);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                // 未知仓库布局、并发更新及坏记录都不能覆盖已有库存。
            }
        }
        return new Ae2Snapshot(Ae2Status.UNAVAILABLE, List.of());
    }

    /** 一次只转换一件可回收容器。以转换后重新读出的装量核对容器 API 的返回值。 */
    public record FluidExchange(ItemKey fluid, int amount, ItemStack input, ItemStack output, boolean deposit) {
        static FluidExchange verified(ItemStack input, ItemStack output, FluidStack fluid, long amount, boolean deposit) {
            if (fluid == null || fluid.tag != null || amount <= 0 || amount > fluid.amount
                    || output == null || output.getItem() == null || output.stackSize != 1
                    || !ItemKeyAdapter.canSupplyMachineFluid(output.copy())) return null;
            FluidStack after = ItemKeyAdapter.getContainedFluid(output.copy());
            FluidStack prior = ItemKeyAdapter.getContainedFluid(input.copy());
            if (deposit ? amount != fluid.amount || after != null
                    : after == null || !fluid.isFluidEqual(after) || prior != null && !prior.isFluidEqual(fluid)
                    || after.amount != amount + (prior == null ? 0 : prior.amount)) return null;
            ItemKey key = ItemKeyAdapter.fromFluid(fluid);
            return key == null ? null : new FluidExchange(key, (int) amount, input, output, deposit);
        }

        /** ME 在空间不足或并发取料时可能只收发一部分。只接受能从同一原件复现的实际回包。 */
        public FluidExchange partialResult(ItemStack returned) {
            if (returned == null || returned.stackSize != 1 || returned.getItem() != input.getItem()
                    || !(input.getItem() instanceof IFluidContainerItem cell)) return null;
            try {
                FluidStack contents = cell.getFluid(returned.copy());
                if (contents == null || contents.tag != null || contents.amount <= 0
                        || !fluid.equals(ItemKeyAdapter.fromFluid(contents))) return null;
                FluidStack prior = cell.getFluid(input.copy());
                int moved = deposit ? amount - contents.amount : contents.amount - (prior == null ? 0 : prior.amount);
                if (moved <= 0 || moved >= amount) return null;
                ItemStack copy = input.copy();
                if (deposit) {
                    FluidStack drained = cell.drain(copy, moved, true);
                    if (drained == null || drained.amount != moved || !contents.isFluidEqual(drained)) return null;
                } else {
                    var addition = contents.copy();
                    addition.amount = moved;
                    if (cell.fill(copy, addition, true) != moved) return null;
                }
                return ClickPrediction.same(copy, returned) ? new FluidExchange(fluid, moved, input, copy, deposit) : null;
            } catch (RuntimeException | LinkageError incompatible) {
                return null;
            }
        }
    }

    /** request 为 null 时预演单个已装液容器的回存。预演不触碰背包里的原件。 */
    public static FluidExchange ae2FluidExchange(ItemStack source, FluidStack request) {
        if (source == null || source.getItem() == null || source.stackSize <= 0) return null;
        initAe2();
        if (!ae2Available) return null;
        try {
            return Ae2FluidContainers.preview(source, request);
        } catch (RuntimeException | LinkageError incompatible) {
            return null;
        }
    }

    public static boolean sendAe2FluidExchange(Minecraft mc, Container open, Ae2Snapshot prior, FluidExchange exchange) {
        if (!isAe2MonitorableContainer(open) || exchange == null || prior == null || !prior.fluidChannel()) return false;
        try {
            return Ae2FluidContainers.send(mc, open, prior, exchange);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            throw new ClickReceipts.Hold(com.gtnhrts.client.RtsI18n.zhEn("ME 流体操作未确认，请核对终端和手中容器",
                    "Unconfirmed fluid transfer. Check the ME terminal and held container"));
        }
    }

    public static List<StoredEntry> readOpenAe2GuiRepo(Minecraft mc) {
        return mc == null || mc.thePlayer == null ? Collections.emptyList()
                : readAe2Snapshot(mc, mc.thePlayer.openContainer).entries();
    }

    public static List<StoredEntry> readOpenAe2GuiRepo(GuiScreen gui) {
        if (!(gui instanceof GuiContainer container) || !isAe2MonitorableContainer(container.inventorySlots))
            return Collections.emptyList();
        Minecraft mc = Minecraft.getMinecraft();
        try {
            if (gui == Ae2Repository.active(mc, container.inventorySlots))
                return readAe2Snapshot(mc, container.inventorySlots).entries();
        } catch (RuntimeException | LinkageError incompatible) {
            // 过期 GUI 不能回退读取别的窗口。
        }
        return Collections.emptyList();
    }

    /** Preserve the original one-action contract for callers without batch receipt tracking. */
    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted, boolean fullStack) {
        return tryWithdrawFromOpenAe2Terminal(mc, open, wanted, fullStack, 0);
    }

    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted,
                                                         boolean fullStack, int remainingUnits) {
        return tryWithdrawFromOpenAe2Terminal(mc, open, wanted, fullStack, remainingUnits, null);
    }

    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted,
            boolean fullStack, int remainingUnits, java.util.function.Predicate<ItemStack> permitted) {
        return requestAe2Items(mc, open, wanted, fullStack, remainingUnits, permitted, 1, false) != null;
    }

    /** A confirmed cursor stack is independent of any unrelated gains in the inventory. */
    public record Ae2Transfer(ItemStack sample, int packets, int maxItems, boolean cursor) {
        public boolean cursorReady(ItemStack held) {
            // IC2 读取空单元时会生成 {}，AE 原型和实际光标可能只差这个空标签。
            // 与窗口回执共用相同的比对，装液、命名、充电等有效标签仍须完全一致。
            if (!cursor || held == null || !ClickPrediction.sameKind(sample, held))
                throw new ClickReceipts.Hold("AE2 取料时光标物品与请求不符，请核对背包和终端");
            if (held.stackSize <= 0 || held.stackSize > maxItems)
                throw new ClickReceipts.Hold("AE2 取料时光标有 " + held.stackSize + " 个，预计最多 " + maxItems + " 个");
            // SPLIT is one action and can legitimately return less than half a stack.
            // Several queued singles produce intermediate cursor updates. Wait for the last.
            return packets == 1 || held.stackSize == maxItems;
        }
    }

    public static Ae2Transfer requestAe2Items(Minecraft mc, Container open, ItemKey wanted,
            boolean fullStack, int remainingUnits, java.util.function.Predicate<ItemStack> permitted,
            int packetBudget, boolean allowBatch) {
        return requestAe2Items(mc, open, wanted, fullStack, remainingUnits, permitted, packetBudget, allowBatch, false);
    }

    public static Ae2Transfer requestAe2Items(Minecraft mc, Container open, ItemKey wanted,
            boolean fullStack, int remainingUnits, java.util.function.Predicate<ItemStack> permitted,
            int packetBudget, boolean allowBatch, boolean allowReturn) {
        if (mc == null || mc.thePlayer == null || open == null || wanted == null
                || mc.thePlayer.inventory.getItemStack() != null || openedTerminal(mc, open, null) == null
                || aeNetworkInstance == null || mAeSendToServer == null) return null;
        int windowId = open.windowId;
        boolean dispatching = false;
        try {
            var selection = Ae2Repository.select(mc, open,
                    stack -> scoreMatchingAeStack(stack, wanted, remainingUnits, permitted));
            if (selection == null || selection.sample() == null) return null;
            Object target = selection.target();
            ItemStack actual = selection.sample();
            int maxStack = actual.getMaxStackSize();
            if (fullStack && remainingUnits > 0) {
                int units = 1;
                if (wanted.isFluid()) {
                    FluidStack fluid = ItemKeyAdapter.getContainedFluid(actual);
                    if (fluid == null || fluid.amount <= 0) return null;
                    units = fluid.amount;
                }
                fullStack = Ae2Withdrawal.canTakeStack(remainingUnits, maxStack, units);
            }
            boolean plain = allowBatch && ctorPacketMonitorableAction != null && !wanted.isFluid()
                    && maxStack > 1 && !actual.isItemStackDamageable() && !actual.hasTagCompound()
                    && !actual.getItem().hasContainerItem(actual);
            int room = 1;
            if (plain && !fullStack) {
                var slot = GuiClickDriver.cursorDestination(open, actual, Math.max(1, Math.min(remainingUnits, maxStack)));
                if (slot == null) slot = GuiClickDriver.cursorDestination(open, actual);
                if (slot == null) return null;
                room = Math.min(slot.getSlotStackLimit(), maxStack) - (slot.getHasStack() ? slot.getStack().stackSize : 0);
            }
            var batch = plain && allowReturn && !fullStack
                    ? Ae2Withdrawal.rounded(remainingUnits, maxStack, selection.count(), room, packetBudget) : null;
            if (batch == null) batch = Ae2Withdrawal.plan(fullStack, remainingUnits, maxStack,
                    selection.count(), room, packetBudget, plain);
            if (batch == null) return null;
            Method setTarget = findSetTargetStackMethod(open.getClass());
            Method getTarget = GtMachineInspector.ReflectionCache.findMethod(open.getClass(), "getTargetStack");
            if (setTarget == null || getTarget == null) return null;
            Object[] packets = new Object[batch.packets()];
            for (int i = 0; i < packets.length; i++) {
                packets[i] = withdrawalPacket(batch.action());
                if (packets[i] == null) return null;
            }
            if (mc.thePlayer.openContainer != open || open.windowId != windowId
                    || mc.thePlayer.inventory.getItemStack() != null) return null;
            // setTargetStack 自身可能分包发送目标。自此发生异常不能按“未发送”重试。
            dispatching = true;
            setTarget.invoke(open, target);
            // AE2 序列化失败时可能直接返回，仍持有上一次的目标。不能对旧目标继续发取物动作。
            if (!target.equals(getTarget.invoke(open)) || mc.thePlayer.openContainer != open
                    || open.windowId != windowId || mc.thePlayer.inventory.getItemStack() != null)
                throw new ClickReceipts.Hold("AE2 取物目标未确认或窗口已变化，已停止后续取物");
            for (Object packet : packets) mAeSendToServer.invoke(aeNetworkInstance, packet);
            return new Ae2Transfer(actual, batch.packets(), batch.maxItems(), batch.cursor());
        } catch (ClickReceipts.Hold hold) {
            throw hold;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            if (dispatching) throw new ClickReceipts.Hold("AE2 取物发送状态未知，请核对终端、光标和背包");
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 withdrawal unavailable: {}", ex.getClass().getSimpleName());
            return null;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object withdrawalPacket(String action) throws ReflectiveOperationException {
        // 旧版没有 PICKUP_SINGLE 时不能改用 PICKUP_OR_SET_DOWN，它可能取出一整组。
        if (ctorPacketMonitorableAction != null && clsMonitorableAction != null)
            return ctorPacketMonitorableAction.newInstance(Enum.valueOf((Class<Enum>) clsMonitorableAction, action), 0);
        if (ctorPacketInventoryAction == null || clsInventoryAction == null) return null;
        Object legacyAction = Enum.valueOf((Class<Enum>) clsInventoryAction, action);
        return packetInvActionThirdLong ? ctorPacketInventoryAction.newInstance(legacyAction, -1, 0L)
                : ctorPacketInventoryAction.newInstance(legacyAction, -1, 0);
    }

    /** ROLL_DOWN only deposits a single held item. It never starts another withdrawal on an empty cursor. */
    public static void returnCursorExcess(Minecraft mc, Container open, ItemStack held, int extra) {
        if (extra < 1 || extra > Ae2Withdrawal.MAX_BURST || extra >= held.stackSize
                || mc.thePlayer.openContainer != open || mc.thePlayer.inventory.getItemStack() != held
                || openedTerminal(mc, open, null) == null || ctorPacketMonitorableAction == null)
            throw new ClickReceipts.Hold("终端或光标已变化，未退回零头");
        try {
            for (int i = 0; i < extra; i++) mAeSendToServer.invoke(aeNetworkInstance, withdrawalPacket("ROLL_DOWN"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new ClickReceipts.Hold("AE2 余量退回未确认，请核对光标");
        }
    }

    private static long scoreMatchingAeStack(ItemStack stack, ItemKey wanted, int need,
            java.util.function.Predicate<ItemStack> permitted) {
        if (ToolSet1710.isUnusableForCrafting(stack) || !ItemKeyAdapter.stackMatches(stack, wanted)
                || (wanted.isFluid() && ItemKeyAdapter.getContainedFluid(stack) == null)
                || (permitted != null && !permitted.test(stack))) return -1;
        if (wanted.isFluid()) return ItemKeyAdapter.fluidSupplyScore(stack, need);
        if (stack.getMaxStackSize() > 1 && !stack.isItemStackDamageable() && !stack.hasTagCompound())
            return Long.MAX_VALUE;
        return ToolSet1710.getToolRetentionScore(stack);
    }
}
