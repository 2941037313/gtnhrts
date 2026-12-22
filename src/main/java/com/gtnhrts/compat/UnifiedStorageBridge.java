package com.gtnhrts.compat;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.building.projection.StructureLibBridge;
import com.gtnhrts.navigation.world.ToolSet1710;
import com.gtnhrts.production.execution.HeadlessContainerHelper;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.inventory.Container;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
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

    private static final String[] REPO_LIST_FIELD_NAMES = {"list", "view"};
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
    private static Class<?> clsGuiMonitorable;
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
    private static Field fGuiRepo;
    private static Method mGetPart;

    private static volatile boolean baublesInit;
    private static Method mGetBaubles;

    private static volatile boolean aeWirelessInit;
    private static Object aeWirelessRegistry;
    private static Method mIsWirelessTerminal;
    private static Method mGetWirelessTerminalHandler;
    private static Class<?> clsIWirelessTermHandler;
    private static Method mIWirelessGetEncryptionKey;

    private static volatile boolean aeStorageInit;
    private static Object aeStorageRegistry;
    private static Method mCreateAeItemStack;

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

    /** GT++ 分级储罐与数字储罐并非同一实现，必须在实际类型上查找取液方法。 */
    public static FluidStack readGtDigitalTank(TileEntity te) {
        if (!isGtDigitalTank(te)) return null;
        try {
            Object mte = mGetMetaTe.invoke(te);
            if (mte == null) return null;
            for (String name : new String[]{"getDrainableStack", "getFillableStack", "getFluid"}) {
                Method getter = GtMachineInspector.ReflectionCache.findMethod(mte.getClass(), name);
                if (getter == null) continue;
                Object value = getter.invoke(mte);
                if (value instanceof FluidStack && ((FluidStack) value).amount > 0) return ((FluidStack) value).copy();
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // 可选模组接口不匹配时不计入库存。
        }
        return null;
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
        if (!isStandaloneFluidTank(te)) return null;
        String clsName = te.getClass().getName();
        try {
            Field fTank = findFieldInHierarchy(te.getClass(), "tank");
            if (fTank != null) {
                Object tankObj = fTank.get(te);
                if (tankObj instanceof net.minecraftforge.fluids.IFluidTank) {
                    FluidStack fs = ((net.minecraftforge.fluids.IFluidTank) tankObj).getFluid();
                    if (fs != null && fs.getFluid() != null && fs.amount > 0) {
                        return fs;
                    }
                    if (StandaloneFluidTankPolicy.isBuildCraftColumnTankClass(clsName)) {
                        return null;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (!StandaloneFluidTankPolicy.isBuildCraftColumnTankClass(clsName)
                && te instanceof net.minecraftforge.fluids.IFluidHandler) {
            try {
                net.minecraftforge.fluids.FluidTankInfo[] infos = ((net.minecraftforge.fluids.IFluidHandler) te)
                        .getTankInfo(net.minecraftforge.common.util.ForgeDirection.UP);
                if (infos != null) {
                    for (net.minecraftforge.fluids.FluidTankInfo info : infos) {
                        if (info != null && info.fluid != null && info.fluid.getFluid() != null && info.fluid.amount > 0) {
                            return info.fluid;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /** 普通回存优先同种液体。空罐仅允许显式授权，始终排除虚空模式。 */
    public static boolean canReturnFluid(TileEntity tile, FluidStack contents) {
        if (contents == null || contents.getFluid() == null || contents.amount <= 0) return false;
        try {
            if (isGtDigitalTank(tile)) {
                FluidStack current = readGtDigitalTank(tile);
                if (current == null ? !com.gtnhrts.RtsConfig.useEmptyFluidTanks : !current.isFluidEqual(contents)) return false;
                Object machine = mGetMetaTe.invoke(tile);
                Class<?> type = machine.getClass();
                if (GtStorageTank.isDigital(type)
                        && ((boolean) type.getMethod("isVoidFluidFull").invoke(machine)
                        || (boolean) type.getMethod("isVoidFluidPart").invoke(machine))) return false;
                int capacity = (int) type.getMethod("getCapacity").invoke(machine);
                return current == null ? capacity >= contents.amount
                        : StandaloneFluidTankPolicy.fitsExistingFluid(current.amount, capacity, contents.amount);
            }
            if (!isStandaloneFluidTank(tile)) return false;
            if (StandaloneFluidTankPolicy.isEnderIoTankClass(tile.getClass().getName())) {
                Object mode = tile.getClass().getMethod("getVoidMode").invoke(tile);
                if (!(mode instanceof Enum<?> value) || !"NEVER".equals(value.name())) return false;
            }
            Field field = findFieldInHierarchy(tile.getClass(), "tank");
            if (field == null || !(field.get(tile) instanceof net.minecraftforge.fluids.IFluidTank tank)) return false;
            FluidStack current = tank.getFluid();
            if (current == null) return com.gtnhrts.RtsConfig.useEmptyFluidTanks && tank.getCapacity() >= contents.amount;
            return current.isFluidEqual(contents)
                    && StandaloneFluidTankPolicy.fitsExistingFluid(current.amount, tank.getCapacity(), contents.amount);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return false;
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
                    clsGuiMonitorable = Class.forName("appeng.client.gui.implementations.GuiMEMonitorable");
                    fGuiRepo = clsGuiMonitorable.getDeclaredField("repo");
                    fGuiRepo.setAccessible(true);
                } catch (Throwable ignored) {}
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
                        if (pt.length == 3 && pt[0] == clsInventoryAction && (pt[2] == long.class || pt[2] == int.class)) {
                            ctorPacketInventoryAction = c;
                            packetInvActionThirdLong = (pt[2] == long.class);
                            break;
                        }
                    }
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

    private static void initAeStorage() {
        if (aeStorageInit) return;
        synchronized (UnifiedStorageBridge.class) {
            if (aeStorageInit) return;
            try {
                Class<?> aeApiCls = Class.forName("appeng.api.AEApi");
                Object api = aeApiCls.getMethod("instance").invoke(null);
                aeStorageRegistry = api.getClass().getMethod("storage").invoke(api);
                if (aeStorageRegistry != null) {
                    mCreateAeItemStack = aeStorageRegistry.getClass().getMethod("createItemStack", ItemStack.class);
                }
            } catch (Throwable ignored) {}
            aeStorageInit = true;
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
        if (stack == null || stack.getItem() == null) return false;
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
                            if (key != null && !key.isEmpty()) return true;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (clsIWirelessTermHandler != null && mIWirelessGetEncryptionKey != null
                && clsIWirelessTermHandler.isInstance(stack.getItem())) {
            try {
                String key = (String) mIWirelessGetEncryptionKey.invoke(stack.getItem(), stack);
                return key != null && !key.isEmpty();
            } catch (Throwable ignored) {
                return false;
            }
        }
        return false;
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

    /**
     * 使用 100% 合规的原版 {@code sendUseItem} 右键（或在穿戴于 Baubles 时调用 WCT 官方 {@code PacketOpenGui}）打开玩家已绑定的 AE2 无线终端。
     * 若已发送打开请求则返回 {@code 1}；若刚交换到快捷栏（需等待 2 tick 后再使用）则返回 {@code 0}；若未找到终端则返回 {@code -1}。
     */
    public static int tryOpenPlayerWirelessTerminal(Minecraft mc) {
        return tryOpenPlayerWirelessTerminal(mc, -1);
    }

    public static int tryOpenPlayerWirelessTerminal(Minecraft mc, int reservedSlot) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return -1;
        ItemStack worn = findLinkedWirelessTerminalInBaubles(mc.thePlayer);
        if (isWirelessCraftingTerminal(worn)
                && (isWct(worn) ? trySendWctOpenGuiPacket() : openWornUltraTerminal())) return 1;
        int slot = findLinkedWirelessTerminalSlot(mc.thePlayer);
        if (slot < 0 || slot == reservedSlot) return -1;
        if (slot >= 9) {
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
                        || cn.contains("PartPatternTerminal") || cn.contains("PartFluidTerminal"))) {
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
            Method destinations = clsContainerMonitorable.getMethod("getValidDestinationSlots", boolean.class, ItemStack.class);
            Object slots = destinations.invoke(open, true, stack);
            return slots instanceof List<?> list && list.isEmpty();
        } catch (NoSuchMethodException legacy) {
            // Older terminals lack this query. Do not risk shifting into a physical slot.
            return false;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** Same single-craft operation as AEBaseGui. The server returns the result on the cursor. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean craftOne(Container open, net.minecraft.inventory.Slot result) {
        if (!isAe2MonitorableContainer(open) || result == null
                || !"appeng.container.slot.SlotCraftingTerm".equals(result.getClass().getName())
                || result.slotNumber < 0 || result.slotNumber >= open.inventorySlots.size()
                || open.inventorySlots.get(result.slotNumber) != result
                || ctorPacketInventoryAction == null || clsInventoryAction == null
                || aeNetworkInstance == null || mAeSendToServer == null) return false;
        try {
            Object action = Enum.valueOf((Class<Enum>) clsInventoryAction, "CRAFT_ITEM");
            Object packet = packetInvActionThirdLong
                    ? ctorPacketInventoryAction.newInstance(action, result.slotNumber, 0L)
                    : ctorPacketInventoryAction.newInstance(action, result.slotNumber, 0);
            mAeSendToServer.invoke(aeNetworkInstance, packet);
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

    /** AE2 的窗口目标可能是 ME 箱、线缆上的终端部件或随身终端。 */
    public static BlockPos3 openedTerminal(Minecraft mc, Container open, BlockPos3 lookedAt) {
        if (mc == null || mc.theWorld == null || !isAe2MonitorableContainer(open)) return null;
        BlockPos3 attached = null;
        boolean handheld = false;
        try {
            Method getter = GtMachineInspector.ReflectionCache.findMethod(open.getClass(), "getTarget");
            Object target = getter == null ? null : getter.invoke(open);
            handheld = target != null && clsGuiItemObject != null && clsGuiItemObject.isInstance(target);
            if (!handheld && target != null) {
                if (!(target instanceof TileEntity)) {
                    Method tile = GtMachineInspector.ReflectionCache.findMethod(target.getClass(), "getTile");
                    target = tile == null ? null : tile.invoke(target);
                }
                if (target instanceof TileEntity te && !te.isInvalid() && te.getWorldObj() == mc.theWorld
                        && isAe2TerminalOrChest(te)) {
                    attached = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // 兼容没有公开目标接口的旧版 AE2。
        }
        if (lookedAt != null && !isAe2TerminalOrChest(mc.theWorld.getTileEntity(lookedAt.x, lookedAt.y, lookedAt.z))) {
            lookedAt = null;
        }
        boolean wirelessFallback = !handheld && attached == null && lookedAt == null
                && hasLinkedWirelessTerminal(mc.thePlayer);
        return Ae2TerminalLocation.resolve(attached, handheld, lookedAt, wirelessFallback);
    }

    private static Iterable<?> readAeRepoList(Object repo) {
        if (repo == null) return null;
        Class<?> repoCls = repo.getClass();
        for (String fn : REPO_LIST_FIELD_NAMES) {
            Field f = GtMachineInspector.ReflectionCache.findField(repoCls, fn);
            if (f != null) {
                try {
                    Object val = f.get(repo);
                    if (val instanceof Iterable) {
                        return (Iterable<?>) val;
                    }
                } catch (Throwable ignored) {}
            }
        }
        return null;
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

    /**
     * 从当前激活的 AE2 {@code GuiMEMonitorable} 实时 {@code ItemRepo} 中读取 ME 网络库存的纯客户端方法
     * （同时支持可见 GUI 模式与无头 RTS {@code BuilderScreen} 模式）。
     */

    public static List<StoredEntry> readOpenAe2GuiRepo(Minecraft mc) {
        if (mc == null) return Collections.emptyList();
        GuiScreen active = HeadlessContainerHelper.getActiveHeadlessGui();
        if (active != null) {
            List<StoredEntry> hidden = readOpenAe2GuiRepo(active);
            if (!hidden.isEmpty()) return hidden;
        }
        return readOpenAe2GuiRepo(mc.currentScreen);
    }

    /**
     * 从已打开的 AE2 {@code GuiMEMonitorable} 实时 {@code ItemRepo} 中纯客户端读取 ME 网络存储内容。
     */
    public static List<StoredEntry> readOpenAe2GuiRepo(GuiScreen gui) {
        if (gui == null) return Collections.emptyList();
        initAe2();
        if (!ae2Available || clsGuiMonitorable == null || !clsGuiMonitorable.isInstance(gui) || fGuiRepo == null) {
            return Collections.emptyList();
        }
        try {
            Object repo = fGuiRepo.get(gui);
            Iterable<?> list = readAeRepoList(repo);
            if (list == null) return Collections.emptyList();

            List<StoredEntry> out = new ArrayList<>();
            Class<?> lastAeCls = null;
            Method mGetStackSize = null;
            Method mGetItemStack = null;
            for (Object aeStack : list) {
                if (aeStack == null) continue;
                Class<?> aeCls = aeStack.getClass();
                if (aeCls != lastAeCls) {
                    lastAeCls = aeCls;
                    mGetStackSize = GtMachineInspector.ReflectionCache.findMethod(aeCls, "getStackSize");
                    mGetItemStack = GtMachineInspector.ReflectionCache.findMethod(aeCls, "getItemStack");
                }
                if (mGetStackSize == null || mGetItemStack == null) continue;
                long qty = ((Number) mGetStackSize.invoke(aeStack)).longValue();
                if (qty <= 0L) continue;
                ItemStack mcStack = (ItemStack) mGetItemStack.invoke(aeStack);
                if (mcStack != null && mcStack.getItem() != null) {
                    mcStack.stackSize = 1;
                    out.add(new StoredEntry(mcStack, (int) Math.min(MAX_SAFE_READ_COUNT, qty)));
                }
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    /**
     * 纯客户端 ME 终端取物：设置 {@code ContainerMEMonitorable} 的目标 AE 物品堆叠（或从客户端缓存库匹配），
     * 并发送 AE2 官方 {@code PacketMonitorableAction} / {@code PacketInventoryAction} 将物品直接提取到玩家背包，无需保持可见 GUI！
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted, boolean fullStack) {
        // 产线已按本次应收产量及投料前库存算好能否整组提取。
        return tryWithdrawFromOpenAe2Terminal(mc, open, wanted, fullStack, 0);
    }

    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted,
                                                         boolean fullStack, int remainingUnits) {
        return tryWithdrawFromOpenAe2Terminal(mc, open, wanted, fullStack, remainingUnits, null);
    }

    public static boolean tryWithdrawFromOpenAe2Terminal(Minecraft mc, Container open, ItemKey wanted,
            boolean fullStack, int remainingUnits, java.util.function.Predicate<ItemStack> permitted) {
        if (mc == null || open == null || wanted == null) return false;
        initAe2();
        if (!ae2Available || !isAe2MonitorableContainer(open)
                || aeNetworkInstance == null || mAeSendToServer == null) {
            return false;
        }
        try {
            Object targetAeStack = findAeStackInOpenMonitorable(mc, open, wanted, remainingUnits, permitted);
            if (targetAeStack == null) return false;
            if (fullStack && remainingUnits > 0) {
                Method getItem = GtMachineInspector.ReflectionCache.findMethod(targetAeStack.getClass(), "getItemStack");
                ItemStack actual = getItem == null ? null : (ItemStack) getItem.invoke(targetAeStack);
                if (actual == null) return false;
                int units = 1;
                if (wanted.isFluid()) {
                    FluidStack fluid = ItemKeyAdapter.getContainedFluid(actual);
                    if (fluid == null || fluid.amount <= 0) return false;
                    units = fluid.amount;
                }
                fullStack = Ae2Withdrawal.canTakeStack(remainingUnits, actual.getMaxStackSize(), units);
            }

            Method mSetTarget = findSetTargetStackMethod(open.getClass());
            if (mSetTarget == null) return false;
            mSetTarget.invoke(open, targetAeStack);

            // Bug #79（GTNH 2.9.0 AE2 rv3-beta-1095-GTNH）：ME 终端取物现使用 PacketMonitorableAction(MonitorableAction, int)！
            if (ctorPacketMonitorableAction != null && clsMonitorableAction != null) {
                Object actionEnum = Enum.valueOf((Class<Enum>) clsMonitorableAction,
                        fullStack ? "SHIFT_CLICK" : "PICKUP_SINGLE");
                Object pkt = ctorPacketMonitorableAction.newInstance(actionEnum, 0);
                mAeSendToServer.invoke(aeNetworkInstance, pkt);
                return true;
            }

            // 旧版 AE2 回退路径（使用合法 InventoryAction 枚举常量的 PacketInventoryAction）
            if (ctorPacketInventoryAction == null || clsInventoryAction == null) return false;
            Object actionEnum = Enum.valueOf((Class<Enum>) clsInventoryAction,
                    fullStack ? "SHIFT_CLICK" : "PICKUP_OR_SET_DOWN");
            Object pkt = packetInvActionThirdLong
                    ? ctorPacketInventoryAction.newInstance(actionEnum, -1, 0L)
                    : ctorPacketInventoryAction.newInstance(actionEnum, -1, 0);
            mAeSendToServer.invoke(aeNetworkInstance, pkt);
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[UnifiedStorage] AE2 withdrawal failed: {}", t.toString());
            return false;
        }
    }

    private static Object findAeStackInOpenMonitorable(Minecraft mc, Container open, ItemKey wanted,
            int need, java.util.function.Predicate<ItemStack> permitted) {
        // 1. 检查活动的 GuiMEMonitorable 缓存库（可见界面或无头 RTS BuilderScreen 界面）
        GuiScreen[] candidates = new GuiScreen[]{
                HeadlessContainerHelper.getActiveHeadlessGui(),
                mc.currentScreen
        };
        for (GuiScreen screen : candidates) {
            if (screen instanceof net.minecraft.client.gui.inventory.GuiContainer
                    && ((net.minecraft.client.gui.inventory.GuiContainer) screen).inventorySlots == open
                    && clsGuiMonitorable != null && clsGuiMonitorable.isInstance(screen) && fGuiRepo != null) {
                try {
                    Object repo = fGuiRepo.get(screen);
                    Iterable<?> list = readAeRepoList(repo);
                    if (list != null) {
                        // 遍历 AE 终端缓存仓库按工具健康度与耐久择优选择（避免盲取首个濒临损坏的残血工具）
                        Object bestAe = null;
                        long bestScore = -1L;
                        for (Object aeStack : list) {
                            long score = scoreMatchingAeStack(aeStack, wanted, need, permitted);
                            if (score > bestScore) {
                                bestScore = score;
                                bestAe = aeStack;
                                // 普通可堆叠无 NBT 材料命中满分 2_000_000_000L 时无需继续扫描，立即短路退出
                                if (!wanted.isFluid() && bestScore >= 2_000_000_000L) break;
                            }
                        }
                        if (bestAe != null) return bestAe;
                    }
                } catch (Throwable ignored) {}
            }
        }
        // 单元的 NBT 和实际装液量必须来自终端。按图标构造的满单元无法匹配半满单元。
        if (permitted != null || Ae2Withdrawal.requiresRealStack(wanted)) return null;
        // 2. 回退路径：通过 AEApi.instance().storage().createItemStack(...) 直接构造 AEItemStack
        initAeStorage();
        if (aeStorageRegistry != null && mCreateAeItemStack != null) {
            try {
                ItemStack mcProto = ItemKeyAdapter.toStack(wanted);
                if (mcProto != null) {
                    return mCreateAeItemStack.invoke(aeStorageRegistry, mcProto);
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    /**
     * 对 AE 终端仓库中的单个候选 {@code IAEItemStack} 进行匹配校验与优先级打分：
     * <ul>
     *   <li>数量为 0、已彻底无法用于合成的工具、物品/流体不匹配时一律返回 {@code -1L}；</li>
     *   <li>普通可堆叠无损伤无 NBT 的常规材料返回最高分 {@code 2_000_000_000L} 以支持快速短路；</li>
     *   <li>工具或带 NBT 物品返回 {@link ToolSet1710#getToolRetentionScore(ItemStack)}，确保优先提取健康高耐久工具。</li>
     * </ul>
     */
    private static long scoreMatchingAeStack(Object aeStack, ItemKey wanted, int need,
            java.util.function.Predicate<ItemStack> permitted) {
        if (aeStack == null) return -1L;
        try {
            Class<?> aeCls = aeStack.getClass();
            Method mGetStackSize = GtMachineInspector.ReflectionCache.findMethod(aeCls, "getStackSize");
            Method mGetItemStack = GtMachineInspector.ReflectionCache.findMethod(aeCls, "getItemStack");
            if (mGetStackSize == null || mGetItemStack == null) return -1L;
            long qty = ((Number) mGetStackSize.invoke(aeStack)).longValue();
            if (qty <= 0L) return -1L;
            ItemStack mcStack = (ItemStack) mGetItemStack.invoke(aeStack);
            // 剔除空堆及彻底无法完成哪怕 1 次合成的报废/濒碎工具，防止从 AE 抽出不可用废品占格
            if (mcStack == null || ToolSet1710.isUnusableForCrafting(mcStack)) {
                return -1L;
            }
            if (!ItemKeyAdapter.stackMatches(mcStack, wanted)
                    || (wanted.isFluid() && ItemKeyAdapter.getContainedFluid(mcStack) == null)) {
                return -1L;
            }
            if (permitted != null && !permitted.test(mcStack)) return -1L;
            if (wanted.isFluid()) return ItemKeyAdapter.fluidSupplyScore(mcStack, need);
            // 可堆叠、不可损耗且无 NBT 的普通物资之间完全等价，直接赋予满分以短路后续遍历
            if (mcStack.getMaxStackSize() > 1 && !mcStack.isItemStackDamageable() && !mcStack.hasTagCompound()) {
                return 2_000_000_000L;
            }
            return ToolSet1710.getToolRetentionScore(mcStack);
        } catch (Throwable ignored) {
            return -1L;
        }
    }
}
