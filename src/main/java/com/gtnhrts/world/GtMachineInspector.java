package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnewhorizon.structurelib.alignment.IAlignment;
import cpw.mods.fml.common.Loader;
import gregtech.api.GregTechAPI;
import gregtech.api.interfaces.ICleanroomReceiver;
import gregtech.api.interfaces.IHeatingCoil;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.MetaPipeEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEBasicMachineBronze;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.metatileentity.implementations.MTEHatchInput;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import gregtech.api.metatileentity.implementations.MTEHatchOutput;
import gregtech.api.metatileentity.implementations.MTEHatchOutputBus;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import gregtech.common.covers.CoverArm;
import gregtech.common.covers.CoverConveyor;
import gregtech.common.covers.CoverPump;
import gregtech.common.covers.modes.TransferMode;
import gregtech.api.recipe.RecipeMap;
import gregtech.common.tileentities.machines.multi.MTECleanroom;
import gregtech.common.tileentities.machines.multi.MTEElectricBlastFurnace;
import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 受保护的 GT5U（GT5-Unofficial）TileEntity 检查器，支持单方块机器、多方块结构（EBF、LCR、蒸馏塔等）、
 * 纯客户端三维结构仓室/总线自动发现、EBF 线圈炉温计算以及超净间（Cleanroom）检测。
 */
public final class GtMachineInspector {
    private static final boolean GT_LOADED = detectGtLoaded();

    private static boolean detectGtLoaded() {
        try {
            return Loader.isModLoaded("gregtech");
        } catch (Throwable ignored) {
            return false;
        }
    }
    private static final int[][] DIRS6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    /**
     * 带负向查找哨兵的线程安全反射句柄缓存，使每 tick 的机器与锅炉轮询无需重复遍历父类继承链，
     * 也不会在缺失字段/方法时反复抛出 {@link NoSuchFieldException} / {@link NoSuchMethodException}。零 Minecraft 类依赖。
     */
    public static final class ReflectionCache {
        private static final Class<?>[] EMPTY_PARAMS = new Class<?>[0];
        private static final FieldHolder MISSING_FIELD = new FieldHolder(null);
        private static final MethodHolder MISSING_METHOD = new MethodHolder(null);
        private static final ConcurrentHashMap<FieldKey, FieldHolder> FIELD_CACHE = new ConcurrentHashMap<>();
        private static final ConcurrentHashMap<MethodKey, MethodHolder> METHOD_CACHE = new ConcurrentHashMap<>();

        private static final class FieldHolder {
            final Field field;
            FieldHolder(Field field) { this.field = field; }
        }

        private static final class MethodHolder {
            final Method method;
            MethodHolder(Method method) { this.method = method; }
        }

        private static final class FieldKey {
            final Class<?> owner;
            final String name;
            final int hash;

            FieldKey(Class<?> owner, String name) {
                this.owner = owner;
                this.name = name;
                this.hash = 31 * System.identityHashCode(owner) + name.hashCode();
            }

            @Override
            public boolean equals(Object o) {
                if (this == o) return true;
                if (!(o instanceof FieldKey)) return false;
                FieldKey that = (FieldKey) o;
                return this.owner == that.owner && this.name.equals(that.name);
            }

            @Override
            public int hashCode() {
                return hash;
            }
        }

        private static final class MethodKey {
            final Class<?> owner;
            final String name;
            final Class<?>[] params;
            final int hash;

            MethodKey(Class<?> owner, String name, Class<?>[] params) {
                this.owner = owner;
                this.name = name;
                this.params = (params == null || params.length == 0) ? EMPTY_PARAMS : params;
                int h = 31 * System.identityHashCode(owner) + name.hashCode();
                for (Class<?> p : this.params) {
                    h = 31 * h + System.identityHashCode(p);
                }
                this.hash = h;
            }

            @Override
            public boolean equals(Object o) {
                if (this == o) return true;
                if (!(o instanceof MethodKey)) return false;
                MethodKey that = (MethodKey) o;
                return this.owner == that.owner
                        && this.name.equals(that.name)
                        && Arrays.equals(this.params, that.params);
            }

            @Override
            public int hashCode() {
                return hash;
            }
        }

        private ReflectionCache() {}

        public static Field findField(Class<?> clazz, String name) {
            if (clazz == null || name == null || name.isEmpty()) return null;
            FieldKey key = new FieldKey(clazz, name);
            FieldHolder cached = FIELD_CACHE.get(key);
            if (cached != null) {
                return cached.field;
            }
            Field resolved = null;
            Class<?> c = clazz;
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    resolved = f;
                    break;
                } catch (NoSuchFieldException ignored) {
                    c = c.getSuperclass();
                } catch (Throwable ignored) {
                    break;
                }
            }
            FieldHolder holder = resolved != null ? new FieldHolder(resolved) : MISSING_FIELD;
            FIELD_CACHE.putIfAbsent(key, holder);
            return resolved;
        }

        public static Method findMethod(Class<?> clazz, String name, Class<?>... paramTypes) {
            if (clazz == null || name == null || name.isEmpty()) return null;
            Class<?>[] normParams = (paramTypes == null || paramTypes.length == 0) ? EMPTY_PARAMS : paramTypes.clone();
            MethodKey key = new MethodKey(clazz, name, normParams);
            MethodHolder cached = METHOD_CACHE.get(key);
            if (cached != null) {
                return cached.method;
            }
            Method resolved = null;
            try {
                Method m = clazz.getMethod(name, normParams);
                m.setAccessible(true);
                resolved = m;
            } catch (NoSuchMethodException e) {
                Class<?> c = clazz;
                while (c != null) {
                    try {
                        Method m = c.getDeclaredMethod(name, normParams);
                        m.setAccessible(true);
                        resolved = m;
                        break;
                    } catch (NoSuchMethodException ignored) {
                        c = c.getSuperclass();
                    } catch (Throwable ignored) {
                        break;
                    }
                }
            } catch (Throwable ignored) {}
            MethodHolder holder = resolved != null ? new MethodHolder(resolved) : MISSING_METHOD;
            METHOD_CACHE.putIfAbsent(key, holder);
            return resolved;
        }

        public static int readIntField(Object target, String name, int fallback) {
            if (target == null) return fallback;
            Field f = findField(target.getClass(), name);
            if (f == null) return fallback;
            try {
                return f.getInt(target);
            } catch (Throwable ignored) {
                return fallback;
            }
        }

        public static boolean isFieldCached(Class<?> clazz, String name) {
            return clazz != null && name != null && FIELD_CACHE.containsKey(new FieldKey(clazz, name));
        }

        public static boolean isMethodCached(Class<?> clazz, String name, Class<?>... paramTypes) {
            if (clazz == null || name == null) return false;
            Class<?>[] normParams = (paramTypes == null || paramTypes.length == 0) ? EMPTY_PARAMS : paramTypes;
            return METHOD_CACHE.containsKey(new MethodKey(clazz, name, normParams));
        }
    }

    private GtMachineInspector() {}

    public static boolean isGregTechLoaded() {
        return GT_LOADED;
    }

    /** 快速 O(1) 检查 {@code te} 是否属于任意 GregTech TileEntity（单方块、多方块、仓室、管道）。 */
    public static boolean isGregTechTileEntity(TileEntity te) {
        if (!GT_LOADED || te == null) return false;
        try {
            return te instanceof IGregTechTileEntity;
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    /** 只补查机器和多方块主机，不把管道、仓室或超净间作为加工机器。 */
    static int processMachineId(TileEntity tile) {
        if (!isGregTechTileEntity(tile)) return -1;
        try {
            IGregTechTileEntity gt = (IGregTechTileEntity) tile;
            IMetaTileEntity machine = gt.getMetaTileEntity();
            boolean controller = machine instanceof MTEMultiBlockBase && !(machine instanceof MTECleanroom);
            return machine instanceof MTEBasicMachine || controller ? gt.getMetaTileID() : -1;
        } catch (RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

    public static boolean isMachineBlock(World world, BlockPos3 pos) {
        return GT_LOADED && world != null && world.blockExists(pos.x, pos.y, pos.z)
                && world.getBlock(pos.x, pos.y, pos.z) == GregTechAPI.sBlockMachines;
    }

    public static boolean isPendingMachine(TileEntity tile) {
        return isGregTechTileEntity(tile) && ((IGregTechTileEntity) tile).getMetaTileEntity() == null;
    }

    public static boolean isProcessController(TileEntity tile) {
        if (!isGregTechTileEntity(tile)) return false;
        try {
            IMetaTileEntity machine = ((IGregTechTileEntity) tile).getMetaTileEntity();
            return machine instanceof MTEMultiBlockBase && !(machine instanceof MTECleanroom);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 带独立仓室的主机只用于读状态。焦炉和砖高炉有自己的直接进出料槽。 */
    public static boolean usesSeparatePorts(TileEntity tile) {
        return isProcessController(tile) && inspectSlotLayout(tile) == null;
    }

    /** 只判别控制器类型。工作能力由完整结构扫描决定。 */
    static boolean isBlastController(TileEntity tile) {
        if (!isGregTechTileEntity(tile)) return false;
        try {
            return ((IGregTechTileEntity) tile).getMetaTileEntity() instanceof MTEElectricBlastFurnace;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 所有 GT 机器共用一个方块 ID，必须检查内部机器类型才能识别蓄水仓。 */
    public static boolean isWaterReservoir(TileEntity te) {
        if (!isGregTechTileEntity(te)) return false;
        IMetaTileEntity machine = ((IGregTechTileEntity) te).getMetaTileEntity();
        return machine != null && "gtPlusPlus.xmod.gregtech.api.metatileentity.implementations.MTEHatchReservoir"
                .equals(machine.getClass().getName());
    }

    public static WorldStation inspectTileEntity(World world, TileEntity te, BlockPos3 pos) {
        if (!GT_LOADED || te == null) return null;
        try {
            return inspectInternal(world, te, pos);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.debug("Failed to inspect GT tile entity at {}: {}", pos, e.getMessage());
            return null;
        }
    }

    public static WorldStation inspectTileEntity(TileEntity te, BlockPos3 pos) {
        return inspectTileEntity(te != null ? te.getWorldObj() : null, te, pos);
    }

    /**
     * 检测任意 {@link MTECleanroom} 超净间控制器周围的内部包围盒 {@code [minX, minY, minZ, maxX, maxY, maxZ]}
     * （完全兼容纯客户端模式！）。
     */
    public static int[] inspectCleanroomBounds(World world, TileEntity te, BlockPos3 pos) {
        if (!GT_LOADED || world == null || te == null) return null;
        try {
            if (!(te instanceof IGregTechTileEntity)) return null;
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (!(mte instanceof MTECleanroom)) return null;
            MTECleanroom cr = (MTECleanroom) mte;

            int dxMin = readIntField(cr, "dxMin", 0);
            int dxMax = readIntField(cr, "dxMax", 0);
            int dzMin = readIntField(cr, "dzMin", 0);
            int dzMax = readIntField(cr, "dzMax", 0);
            int dyMin = readIntField(cr, "dyMin", 0);
            if (dxMax > dxMin && dzMax > dzMin && dyMin <= -2) {
                return new int[]{
                        pos.x + dxMin, pos.y + dyMin, pos.z + dzMin,
                        pos.x + dxMax, pos.y, pos.z + dzMax
                };
            }
            // 客户端回退方案：从超净间控制器向外扫描顶部的塑料混凝土（Plascrete）/ 过滤器外壳方块
            int negX = scanCleanroomEdge(world, pos, -1, 0);
            int posX = scanCleanroomEdge(world, pos, 1, 0);
            int negZ = scanCleanroomEdge(world, pos, 0, -1);
            int posZ = scanCleanroomEdge(world, pos, 0, 1);
            if (negX <= -1 && posX >= 1 && negZ <= -1 && posZ >= 1) {
                int depth = -4;
                for (int dy = -2; dy >= -14; dy--) {
                    Block floorB = world.getBlock(pos.x, pos.y + dy, pos.z);
                    if (isPlascreteOrCasing(floorB)) {
                        depth = dy;
                        break;
                    }
                }
                return new int[]{
                        pos.x + negX, pos.y + depth, pos.z + negZ,
                        pos.x + posX, pos.y, pos.z + posZ
                };
            }
        } catch (LinkageError | RuntimeException ignored) {}
        return null;
    }

    private static int scanCleanroomEdge(World world, BlockPos3 origin, int stepX, int stepZ) {
        int last = 0;
        for (int i = 1; i <= 7; i++) {
            Block b = world.getBlock(origin.x + stepX * i, origin.y, origin.z + stepZ * i);
            if (isPlascreteOrCasing(b)) {
                last = i * (stepX != 0 ? stepX : stepZ);
            } else {
                break;
            }
        }
        return last;
    }

    private static boolean isPlascreteOrCasing(Block b) {
        if (b == null) return false;
        String name = b.getUnlocalizedName();
        if (name == null) return false;
        String l = name.toLowerCase();
        return l.contains("gt.blockreinforced") || l.contains("gt.blockcasings") || l.contains("cleanroom") || l.contains("plascrete");
    }

    public static SlotLayout inspectSlotLayout(TileEntity te) {
        if (!GT_LOADED || te == null) return null;
        try {
            if (!(te instanceof IGregTechTileEntity)) return null;
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (mte == null) return null;
            if (mte instanceof MTEBasicMachine) {
                MTEBasicMachine bm = (MTEBasicMachine) mte;
                int inputStart = bm.getInputSlot();
                int inputCount = bm.mInputSlotCount;
                int outputStart = bm.getOutputSlot();
                int outputCount = bm.mOutputItems != null ? bm.mOutputItems.length : 0;
                int circuitSlot = bm.getCircuitSlot();
                int specialSlot = bm.getSpecialSlotIndex();
                return new SlotLayout(inputStart, inputCount, outputStart, outputCount, circuitSlot, specialSlot);
            }
            if (mte instanceof MTEHatchInputBus) {
                MTEHatchInputBus bus = (MTEHatchInputBus) mte;
                int size = bus.getSizeInventory();
                int circuit = bus.getCircuitSlot();
                int inCount = circuit >= 0 && circuit < size ? circuit : size;
                return new SlotLayout(0, inCount, -1, 0, circuit, -1);
            }
            if (mte instanceof MTEHatchOutputBus) {
                MTEHatchOutputBus bus = (MTEHatchOutputBus) mte;
                int size = bus.getSizeInventory();
                return new SlotLayout(-1, 0, 0, size, -1, -1);
            }
            // 原始直开 GUI 多方块：焦炉（0 槽进、1 槽出）与砖高炉（0..2 槽进、3..5 槽出）
            String mteCls = mte.getClass().getName();
            if (mteCls.endsWith(".MTECokeOven")) {
                return new SlotLayout(0, 1, 1, 1, -1, -1);
            }
            if (mteCls.endsWith(".MTEBrickedBlastFurnace")) {
                return new SlotLayout(0, 3, 3, 3, -1, -1);
            }
        } catch (LinkageError | RuntimeException e) {
            return null;
        }
        return null;
    }

    /** The overview distinguishes a missing or replaced tile from a known inactive machine. */
    public static Boolean observedActivity(TileEntity te, int expectedId) {
        return readActivity(te, expectedId, true);
    }

    public static boolean isMachineActive(TileEntity te) {
        return Boolean.TRUE.equals(readActivity(te, 0, false));
    }

    private static Boolean readActivity(TileEntity te, int expectedId, boolean verifyTile) {
        if (!GT_LOADED || te == null) return null;
        try {
            if (!(te instanceof IGregTechTileEntity gte)) return null;
            if (verifyTile && (te.isInvalid() || gte.getMetaTileEntity() == null
                    || (expectedId > 0 && gte.getMetaTileID() != expectedId))) return null;
            if (gte.isActive()) return true;
            // GT 多方块在服务端按 mMaxProgresstime > 0 同步 active。客户端关闭 GUI 后的进度值可能已过期。
            if (te.getWorldObj() != null && te.getWorldObj().isRemote) {
                var machine = gte.getMetaTileEntity();
                // GT 焦炉继承多方块基类。砖高炉虽单独实现进度，也按相同方式同步运行标志。
                if (machine instanceof MTEMultiBlockBase
                        || (machine != null && machine.getClass().getName().endsWith(".MTEBrickedBlastFurnace"))) return false;
            }
            return gte.getProgress() > 0;
        } catch (LinkageError | RuntimeException e) {
            return null;
        }
    }

    private static WorldStation inspectInternal(World world, TileEntity te, BlockPos3 pos) {
        if (!(te instanceof IGregTechTileEntity)) return null;
        IGregTechTileEntity gte = (IGregTechTileEntity) te;
        IMetaTileEntity mte = gte.getMetaTileEntity();
        // 区块刚加载时，客户端可能还没收到具体机型。下一轮扫描再识别。
        if (mte == null) return null;

        // 1. GT5U 单方块机器
        if (mte instanceof MTEBasicMachine) {
            MTEBasicMachine basic = (MTEBasicMachine) mte;
            RecipeMap<?> map = basic.getRecipeMap();
            if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) {
                return null;
            }
            int tier = Math.max(1, basic.mTier);
            List<String> singleExtras = new ArrayList<>();
            if (basic instanceof MTEBasicMachineBronze) {
                tier = 1; // 青铜/钢制蒸汽机器可处理 LV 等级（<= 32 EU/t）配方
                String clsLower = basic.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
                String nameLower = basic.getLocalName() != null ? basic.getLocalName().toLowerCase(java.util.Locale.ROOT) : "";
                boolean isHighPressure = clsLower.contains("steel") || nameLower.contains("high pressure")
                        || nameLower.contains("高压") || nameLower.contains("steel") || nameLower.contains("钢");
                singleExtras.add(isHighPressure ? "gt:steam_hp" : "gt:steam_bronze");
            }
            boolean canSelectCircuit = false;
            try {
                canSelectCircuit = basic.allowSelectCircuit();
            } catch (Throwable ignored) {}
            if (!canSelectCircuit) {
                singleExtras.add("gt:no_circuit");
            }
            // Bug #97b + #125：记录精确的物理物品输入与输出槽位数量，防止 6 槽 HV 搅拌机误接
            // 7+ 种输入的配方（如 27x 充能合金粉），并防止单槽 LV/MV 研磨机误接 1+ 号副产物槽配方！
            int inSlots = Math.max(1, basic.mInputSlotCount);
            singleExtras.add("gt:in_slots=" + inSlots);
            // 单方块和独立输入仓使用同一个容量字段。以实际机型为准，未知时才由规划器回退。
            int tankCapacity = basic.getCapacity();
            if (tankCapacity > 0) singleExtras.add("gt:fl_in_mb=" + tankCapacity);
            int outSlots = basic.mOutputItems != null ? Math.max(1, basic.mOutputItems.length) : 1;
            singleExtras.add("gt:out_slots=" + outSlots);
            int circuit = -1;
            try {
                int cSlot = basic.getCircuitSlot();
                if (cSlot >= 0 && basic.mInventory != null && cSlot < basic.mInventory.length) {
                    ItemStack cStack = basic.mInventory[cSlot];
                    if (cStack != null) {
                        circuit = cStack.getItemDamage();
                    }
                }
            } catch (Throwable ignored) {}

            boolean cleanroom = false;
            try {
                if (basic instanceof ICleanroomReceiver) {
                    cleanroom = ((ICleanroomReceiver) basic).getCleanroom() != null;
                }
            } catch (Throwable ignored) {}

            String name = basic.getLocalName();
            if (name == null || name.isEmpty()) {
                name = map.unlocalizedName;
            }
            return new WorldStation(pos, StationType.GT_SINGLEBLOCK, map.unlocalizedName, name,
                    tier, gte.getMetaTileID(), circuit, 0, cleanroom,
                    singleExtras, java.util.Collections.emptyList(),
                    java.util.Collections.emptyList(), java.util.Collections.emptyList(),
                    java.util.Collections.emptyList());
        }

        // 1b. 原始直开 GUI 多方块（焦炉与砖高炉）：
        //     无输入/输出总线仓室 —— 像单方块机器一样直接在控制器 GUI 内装填和收取物品！
        //     Bug #81：注册前先校验多方块结构确实已成型，防止半成品控制器卡死执行器！
        String mteCls = mte.getClass().getName();
        if (mteCls.endsWith(".MTECokeOven") || mteCls.endsWith(".MTEBrickedBlastFurnace")) {
            if (!isPrimitiveMultiblockFormed(world, gte, mte, pos, mteCls)) {
                return null;
            }
            try {
                Method mRecMap = ReflectionCache.findMethod(mte.getClass(), "getRecipeMap");
                RecipeMap<?> map = mRecMap != null ? (RecipeMap<?>) mRecMap.invoke(mte) : null;
                if (map != null && map.unlocalizedName != null && !map.unlocalizedName.isEmpty()) {
                    String name = mte.getLocalName();
                    if (name == null || name.isEmpty()) name = map.unlocalizedName;
                    return WorldStation.gtMachine(pos, map.unlocalizedName, name, 0, gte.getMetaTileID(), -1);
                }
            } catch (Throwable ignored) {}
        }

        // 2. GT5U 多方块控制器（EBF 工业高炉、LCR 大型化学反应器、蒸馏塔、裂化机、热解炉、真空冷冻机等）
        if (mte instanceof MTEMultiBlockBase && !(mte instanceof MTECleanroom)) {
            return inspectMultiblock(world, gte, (MTEMultiBlockBase) mte, pos);
        }

        return null;
    }

    /**
     * 零 Minecraft 依赖的 GT5u 原始直开 GUI 多方块（焦炉 {@code MTECokeOven} 与砖高炉 {@code MTEBrickedBlastFurnace}）
     * 三维砖壳与空心腔体校验策略（[FIX-007]）。
     *
     * <ul>
     *   <li><b>砖高炉（{@code isBbf == true}）</b>：{@code 3x4x3} 结构（{@code yOffset in [-1..+2]}），中心竖井
     *       {@code (dx == 0, dz == 0, yOffset >= 0)} 共 3 格必须为空气或炉内装饰岩浆，其余 32 格非控制器位置为耐火砖外壳
     *       （{@code gregtech:gt.blockcasings4@15}）。</li>
     *   <li><b>焦炉（{@code isBbf == false}）</b>：{@code 3x3x3} 结构（{@code yOffset in [-1..+1]}），<b>仅正中心 1 格</b>
     *       {@code (dx == 0, dz == 0, yOffset == 0)} 为空气，顶盖中心 {@code (0, +1, 0)} 必须为实心外壳/仓室；
     *       其余 25 格非控制器外壳位置同时兼容焦炉砖块（{@code gregtech:gt.blockcasings12@0}）与焦炉砖仓
     *       （{@code gregtech:gt.blockmachines@237} / {@code MTEHatchCokeOven}）。</li>
     * </ul>
     */
    public static final class PrimitiveMultiblockPolicy {
        /** GT5u 焦炉控制器（{@code MTECokeOven}）标准 MetaTileEntity ID。 */
        public static final int COKE_OVEN_META_ID = 236;
        /** GT5u 焦炉专用砖仓（{@code MTEHatchCokeOven}，可替代普通焦炉砖嵌入外壳）标准 MetaTileEntity ID。 */
        public static final int COKE_OVEN_BRICK_HATCH_META_ID = 237;

        private PrimitiveMultiblockPolicy() {}

        /** 返回除控制器自身外必须满足的外壳方块总数：砖高炉 32 块，焦炉 25 块（含封闭顶盖中心）。 */
        public static int expectedShellBlockCount(boolean isBbf) {
            return isBbf ? 32 : 25;
        }

        /**
         * 判断相对控制器的偏移坐标是否属于必须留空的内部空腔格：
         * 砖高炉中心柱 {@code yOffset >= 0} 共 3 格均为空心烟囱，而焦炉仅正中心 {@code yOffset == 0} 1 格为空腔（顶盖中心必须封顶）。
         */
        public static boolean isInteriorHollowCell(boolean isBbf, int dx, int yOffsetFromController, int dz) {
            if (dx != 0 || dz != 0) {
                return false;
            }
            return isBbf ? (yOffsetFromController >= 0) : (yOffsetFromController == 0);
        }

        /** 校验内部空腔格填充物是否合法：两者均允许空气，砖高炉运行期额外兼容内部生成的装饰性静止/流动岩浆。 */
        public static boolean isValidInteriorOccupant(boolean isBbf, boolean isAir, String blockRegistryName) {
            if (isAir) {
                return true;
            }
            if (!isBbf || blockRegistryName == null) {
                return false;
            }
            return "minecraft:lava".equals(blockRegistryName)
                    || "minecraft:flowing_lava".equals(blockRegistryName);
        }

        /** 校验非控制器、非空腔位置是否为合法多方块外壳（砖高炉仅认耐火砖块；焦炉同时支持焦炉砖块与焦炉砖仓 MTEHatchCokeOven）。 */
        public static boolean isValidShellBlock(boolean isBbf,
                                                String blockRegistryName,
                                                int blockMeta,
                                                int gtMetaTileId,
                                                String mteClassName) {
            if (blockRegistryName == null || blockRegistryName.isEmpty()) {
                return false;
            }
            if (isBbf) {
                return "gregtech:gt.blockcasings4".equals(blockRegistryName) && blockMeta == 15;
            }
            if ("gregtech:gt.blockcasings12".equals(blockRegistryName) && blockMeta == 0) {
                return true;
            }
            if ("gregtech:gt.blockmachines".equals(blockRegistryName)) {
                return gtMetaTileId == COKE_OVEN_BRICK_HATCH_META_ID
                        || (mteClassName != null && mteClassName.endsWith(".MTEHatchCokeOven"));
            }
            return false;
        }
    }

    /**
     * 使用纯客户端工作状态与三维砖壳结构校验，检查原始直开 GUI 的 GT5U 多方块（砖高炉或焦炉）是否确实成型（#81 + [FIX-007]）。
     */
    private static boolean isPrimitiveMultiblockFormed(World world, IGregTechTileEntity gte,
                                                       IMetaTileEntity mte, BlockPos3 pos, String mteCls) {
        if (gte.isActive()) return true;
        // 纯客户端三维结构检查（在单人游戏与远程多人服务器中行为完全一致）
        if (world == null) return true;
        try {
            net.minecraftforge.common.util.ForgeDirection front = gte.getFrontFacing();
            if (front == null || front.offsetY != 0) return true;
            net.minecraftforge.common.util.ForgeDirection back = front.getOpposite();
            int cx = pos.x + back.offsetX;
            int cz = pos.z + back.offsetZ;
            boolean isBbf = mteCls.endsWith(".MTEBrickedBlastFurnace");
            int yMin = pos.y - 1;
            int yMax = isBbf ? (pos.y + 2) : (pos.y + 1);
            int expectedBricks = PrimitiveMultiblockPolicy.expectedShellBlockCount(isBbf);
            int foundBricks = 0;
            for (int y = yMin; y <= yMax; y++) {
                int yOffset = y - pos.y;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int bx = cx + dx, bz = cz + dz;
                        if (bx == pos.x && y == pos.y && bz == pos.z) continue;
                        net.minecraft.block.Block b = world.getBlock(bx, y, bz);
                        String rn = b != null ? cpw.mods.fml.common.registry.GameData.getBlockRegistry().getNameForObject(b) : "";
                        // 校验中心空腔格（砖高炉 3 格竖井 vs 焦炉单格中心腔体），若被非法方块堵塞则判定未成型
                        if (PrimitiveMultiblockPolicy.isInteriorHollowCell(isBbf, dx, yOffset, dz)) {
                            boolean isAir = world.isAirBlock(bx, y, bz);
                            if (!PrimitiveMultiblockPolicy.isValidInteriorOccupant(isBbf, isAir, rn)) {
                                return false;
                            }
                            continue;
                        }
                        int meta = world.getBlockMetadata(bx, y, bz);
                        int hatchMetaId = -1;
                        String hatchCls = null;
                        // 焦炉外壳允许混装 GT5u 焦炉砖仓（gregtech:gt.blockmachines@237 / MTEHatchCokeOven），提取其 MTE 元信息参与校验
                        if (!isBbf && "gregtech:gt.blockmachines".equals(rn)) {
                            TileEntity cellTe = world.getTileEntity(bx, y, bz);
                            if (cellTe instanceof IGregTechTileEntity) {
                                IGregTechTileEntity cellGte = (IGregTechTileEntity) cellTe;
                                hatchMetaId = cellGte.getMetaTileID();
                                IMetaTileEntity cellMte = cellGte.getMetaTileEntity();
                                if (cellMte != null) {
                                    hatchCls = cellMte.getClass().getName();
                                }
                            }
                        }
                        if (PrimitiveMultiblockPolicy.isValidShellBlock(isBbf, rn, meta, hatchMetaId, hatchCls)) {
                            foundBricks++;
                        }
                    }
                }
            }
            return foundBricks >= expectedBricks;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public record Controller(String name, int id, java.util.Map<BlockPos3, MultiblockBinding.Port> ports) {
        public Controller { ports = java.util.Map.copyOf(ports); }

        /** GT 客户端的仓室未必参与 tick。按结构坐标读取，不依赖世界的 tick 列表。 */
        static Controller scan(String name, int id, int[] bounds,
                               java.util.function.Function<BlockPos3, MultiblockBinding.Port> readPort) {
            var ports = new java.util.LinkedHashMap<BlockPos3, MultiblockBinding.Port>();
            for (int x = bounds[0]; x <= bounds[1]; x++) {
                for (int z = bounds[4]; z <= bounds[5]; z++) {
                    for (int y = bounds[2]; y <= bounds[3]; y++) {
                        var pos = new BlockPos3(x, y, z);
                        var port = readPort.apply(pos);
                        if (port != null) ports.put(pos, port);
                    }
                }
            }
            return new Controller(name, id, ports);
        }
    }

    public static java.util.Map<BlockPos3, String> controllers(World world, BlockPos3 feet) {
        var result = new java.util.LinkedHashMap<BlockPos3, String>();
        if (!GT_LOADED || world == null) return result;
        for (TileEntity te : StationRegistry.loadedGtTiles(world, feet)) {
            if (!isProcessController(te) || world.getTileEntity(te.xCoord, te.yCoord, te.zCoord) != te) continue;
            try {
                var multi = (MTEMultiBlockBase) ((IGregTechTileEntity) te).getMetaTileEntity();
                var map = multi.getRecipeMap();
                if (map != null) {
                    String name = multi.getLocalName();
                    result.put(new BlockPos3(te.xCoord, te.yCoord, te.zCoord),
                            name == null || name.isEmpty() ? map.unlocalizedName : name);
                }
            } catch (RuntimeException | LinkageError ignored) {}
        }
        return result;
    }

    public static MultiblockBinding.Port portAt(World world, BlockPos3 p) {
        if (!world.blockExists(p.x, p.y, p.z)) return null;
        TileEntity tile = world.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()) return null;
        return portOf(gt);
    }

    static MultiblockBinding.Port portOf(IGregTechTileEntity gt) {
        IMetaTileEntity m = gt.getMetaTileEntity();
        if (m == null || m instanceof MTEMultiBlockBase || m instanceof gregtech.common.tileentities.machines.IDualInputHatch
                || gt.getMetaTileID() == gregtech.api.enums.MetaTileEntityIDs.Hatch_Input_Steam.ID) return null;
        String cls = m.getClass().getSimpleName();
        if (cls.endsWith("ME") || cls.contains("BusME") || cls.contains("HatchInputME") || cls.contains("HatchOutputME"))
            return null;
        MultiblockBinding.Kind kind;
        if (m instanceof MTEHatchInputBus || cls.contains("SteamBusInput")) kind = MultiblockBinding.Kind.ITEM_IN;
        else if (m instanceof MTEHatchOutputBus || cls.contains("SteamBusOutput")) kind = MultiblockBinding.Kind.ITEM_OUT;
        else if (m instanceof MTEHatchInput) kind = MultiblockBinding.Kind.FLUID_IN;
        else if (m instanceof MTEHatchOutput) kind = MultiblockBinding.Kind.FLUID_OUT;
        else return null;
        return new MultiblockBinding.Port(kind, gt.getMetaTileID());
    }

    /** 打开邻炉总线前重新核实方块类型、控制器和朝向，避免根据旧扫描记录取错容器。 */
    public static boolean isBlastOutputBus(World world, WorldStation station, BlockPos3 bus) {
        BlockPos3 p = station.pos;
        if (world == null || !world.blockExists(p.x, p.y, p.z)
                || !StorageAccessConfig.get().isMachinePartPermitted(bus, p)) return false;
        TileEntity tile = world.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid() || gt.getMetaTileID() != station.metaTileId
                || !(gt.getMetaTileEntity() instanceof MTEElectricBlastFurnace furnace)) return false;
        var port = controllerPort(world, p, gt, furnace, bus);
        return port != null && port.kind() == MultiblockBinding.Kind.ITEM_OUT;
    }

    private static MultiblockBinding.Port controllerPort(World world, BlockPos3 p, IGregTechTileEntity gt,
                                                         MTEMultiBlockBase multi, BlockPos3 pos) {
        if (p.equals(pos)) return null;
        if (!(multi instanceof MTEElectricBlastFurnace furnace)) {
            var layout = GtStructurePorts.at(world, p, gt, multi);
            if (layout != null) return layout.port(pos);
            return validSteamPort(world, p, multi, pos) ? portAt(world, pos) : null;
        }
        var port = GtBlastFurnace.read(world, pos).port();
        return port != null && GtBlastFurnace.validPort(p, gt.getFrontFacing(), furnace.getExtendedFacing(),
                pos, port.kind()) ? port : null;
    }

    private static int[] controllerBounds(BlockPos3 p, IGregTechTileEntity gt, MTEMultiBlockBase multi, RecipeMap<?> map) {
        if (multi instanceof MTEElectricBlastFurnace furnace) {
            var layout = GtBlastFurnace.layout(p, gt.getFrontFacing(), furnace.getExtendedFacing());
            if (layout == null) return new int[]{p.x, p.x, p.y, p.y, p.z, p.z};
            return layout.bounds();
        }
        var front = gt.getFrontFacing();
        int bx = front != null && front.offsetY == 0 ? -front.offsetX : 0;
        int bz = front != null && front.offsetY == 0 ? -front.offsetZ : 0;
        return MultiblockEnvelopePolicy.computeEnvelopeBounds(p.x, p.y, p.z, bx, bz,
                multi.getClass().getSimpleName(), map.unlocalizedName);
    }

    // 只认 StructureLib 允许替换为总线的机壳。局部坐标以控制器为原点，B 向下、C 向机内。
    private static boolean validSteamPort(World world, BlockPos3 controller, MTEMultiBlockBase multi, BlockPos3 pos) {
        String cls = multi.getClass().getSimpleName();
        if (!MultiblockEnvelopePolicy.steamBody(cls)) return true;
        if (!(multi instanceof IAlignment alignment) || alignment.getExtendedFacing() == null) return false;
        if (!world.blockExists(pos.x, pos.y, pos.z)
                || !(world.getTileEntity(pos.x, pos.y, pos.z) instanceof IGregTechTileEntity part)) return false;
        IMetaTileEntity hatch = part.getMetaTileEntity();
        // 蒸汽机壳只能安装蒸汽总线，不能从销毁仓收货。
        if (hatch == null || (hatch instanceof MTEHatchInputBus && !hatch.getClass().getSimpleName().contains("SteamBusInput"))
                || (hatch instanceof MTEHatchOutputBus && !hatch.getClass().getSimpleName().contains("SteamBusOutput"))) {
            return false;
        }
        var facing = alignment.getExtendedFacing();
        int[] local = new int[3];
        facing.getOffsetABC(new int[]{pos.x - controller.x, pos.y - controller.y, pos.z - controller.z}, local);
        boolean legacy = false;
        if ("MTESteamCompressor".equals(cls)) {
            // 旧版为中空的 3×3×4，七排新版的第二排为实心机壳。
            int[] inner = new int[3];
            facing.getWorldOffset(new int[]{0, 0, 1}, inner);
            int x = controller.x + inner[0], y = controller.y + inner[1], z = controller.z + inner[2];
            if (!world.blockExists(x, y, z)) return false;
            legacy = world.isAirBlock(x, y, z);
        }
        return MultiblockEnvelopePolicy.steamPort(cls, legacy, local[0], local[1], local[2]);
    }

    /** 投料前复查当前控制器、朝向和总线类型，避免沿用拆改前的工位快照。 */
    public static boolean liveItemBus(World world, WorldStation station, BlockPos3 pos, boolean input) {
        return livePort(world, station, pos, input ? MultiblockBinding.Kind.ITEM_IN : MultiblockBinding.Kind.ITEM_OUT,
                station != null && (input ? station.inputBuses : station.outputBuses).contains(pos));
    }

    public static boolean liveFluidHatch(World world, WorldStation station, BlockPos3 pos, boolean input) {
        return livePort(world, station, pos, input ? MultiblockBinding.Kind.FLUID_IN : MultiblockBinding.Kind.FLUID_OUT,
                station != null && (input ? station.inputHatches : station.outputHatches).contains(pos));
    }

    private static boolean livePort(World world, WorldStation station, BlockPos3 pos, MultiblockBinding.Kind expected,
                                    boolean inPlan) {
        if (world == null || station == null || station.pos == null || pos == null) return false;
        if (!inPlan || !StorageAccessConfig.get().isMachinePartPermitted(pos, station.pos)) return false;
        var p = station.pos;
        if (!world.blockExists(p.x, p.y, p.z)) return false;
        var tile = world.getTileEntity(p.x, p.y, p.z);
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid() || gt.getMetaTileID() != station.metaTileId
                || !(gt.getMetaTileEntity() instanceof MTEMultiBlockBase multi)) return false;
        var port = controllerPort(world, p, gt, multi, pos);
        return port != null && port.kind() == expected;
    }

    /** 同一仓室可同时属于多个控制器。逐台复核相对位置、类型和权限。 */
    public static Controller portChoices(World world, BlockPos3 p) {
        if (!GT_LOADED || world == null || !world.blockExists(p.x, p.y, p.z)) return null;
        TileEntity tile = world.getTileEntity(p.x, p.y, p.z);
        if (tile == null || tile.isInvalid() || !usesSeparatePorts(tile)) return null;
        try {
            var gt = (IGregTechTileEntity) tile;
            var multi = (MTEMultiBlockBase) gt.getMetaTileEntity();
            var map = multi.getRecipeMap();
            if (map == null) return null;
            var layout = GtStructurePorts.at(world, p, gt, multi);
            if (layout != null) {
                var choices = new java.util.LinkedHashMap<BlockPos3, MultiblockBinding.Port>();
                layout.scan(null, choices::put);
                return new Controller(multi.getLocalName(), gt.getMetaTileID(), choices);
            }
            var bounds = controllerBounds(p, gt, multi, map);
            var rules = StorageAccessConfig.get();
            return Controller.scan(multi.getLocalName(), gt.getMetaTileID(), bounds, pos -> {
                var port = controllerPort(world, p, gt, multi, pos);
                return port != null && rules.isMachinePartPermitted(pos, p) ? port : null;
            });
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public static boolean bindingLive(World world, BlockPos3 controller) {
        var binding = StorageAccessConfig.get().binding(controller);
        if (binding == null) return true;
        if (world == null || !world.blockExists(controller.x, controller.y, controller.z)) return false;
        var tile = world.getTileEntity(controller.x, controller.y, controller.z);
        if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid() || gt.getMetaTileID() != binding.controllerId()
                || !isProcessController(tile)) return false;
        try {
            var multi = (MTEMultiBlockBase) gt.getMetaTileEntity();
            var map = multi.getRecipeMap();
            if (map == null) return false;
            var layout = GtStructurePorts.at(world, controller, gt, multi);
            var bounds = layout == null ? controllerBounds(controller, gt, multi, map) : null;
            for (var entry : binding.ports().entrySet()) {
                var p = entry.getKey();
                if (layout != null) {
                    if (!entry.getValue().equals(layout.port(p))) return false;
                } else if (!MultiblockEnvelopePolicy.isWithinEnvelope(bounds, p.x, p.y, p.z)
                        || !entry.getValue().equals(controllerPort(world, controller, gt, multi, p))) return false;
            }
            return true;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static WorldStation inspectMultiblock(World world, IGregTechTileEntity gte,
                                                  MTEMultiBlockBase multi, BlockPos3 controllerPos) {
        return inspectMultiblock(world, gte, multi, controllerPos,
                confirmedStructure(world, controllerPos, System.nanoTime() - 5_000_000_000L));
    }

    /** 当前窗口的成型回包优先于上一次界面留下的 errorID 时间戳。仍按实物重扫仓室和线圈。 */
    public static WorldStation inspectFormedController(World world, BlockPos3 pos) {
        if (!GT_LOADED || !world.blockExists(pos.x, pos.y, pos.z)) return null;
        try {
            var tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (tile instanceof IGregTechTileEntity gt && !tile.isInvalid()
                    && gt.getMetaTileEntity() instanceof MTEMultiBlockBase multi)
                return inspectMultiblock(world, gt, multi, pos, true);
        } catch (LinkageError | RuntimeException e) {
            GtnhRtsMod.LOG.debug("Cannot rescan controller {}", pos, e);
        }
        return null;
    }

    private static WorldStation inspectMultiblock(World world, IGregTechTileEntity gte,
            MTEMultiBlockBase multi, BlockPos3 controllerPos, Boolean serverFormed) {
        RecipeMap<?> primaryMap = multi.getRecipeMap();
        if (primaryMap == null || primaryMap.unlocalizedName == null || primaryMap.unlocalizedName.isEmpty()) {
            return null;
        }
        // 未收到界面同步时仍允许从实体端口发现候选机器，但不能据此宣称结构成型。

        if (world != null && !world.isRemote) serverFormed = multi.mMachine;
        if (!(multi instanceof MTEElectricBlastFurnace) && Boolean.FALSE.equals(serverFormed)) {
            return null;
        }
        boolean steamMultiUnpressurized = isServerSteamMultiblockUnpressurized(world, controllerPos, gte.isActive());

        String mapId = primaryMap.unlocalizedName;
        List<String> extraMaps = new ArrayList<>();
        if (steamMultiUnpressurized) {
            extraMaps.add("gt:underpowered");
        }
        // FIX-042：检测覆写了 getItemOutputLimit() 的受限输出多方块（如蒸汽研磨机多方块 MTESteamMacerator 仅产出第 1 槽主产物，绝不产出副产物！），
        // 写入 gt:out_slots=<N> 标签以阻断可达性分析、规划器与运行期调度将副产物配方误派发至无副产物能力的多方块。
        try {
            Method mOutLimit = ReflectionCache.findMethod(multi.getClass(), "getItemOutputLimit");
            if (mOutLimit != null) {
                Object rawLim = mOutLimit.invoke(multi);
                if (rawLim instanceof Number) {
                    int itemOutLimit = ((Number) rawLim).intValue();
                    if (itemOutLimit > 0 && itemOutLimit < 99) {
                        extraMaps.add("gt:out_slots=" + itemOutLimit);
                    }
                }
            }
        } catch (Throwable ignored) {}
        // 批量修复 #38：在 GTNH 2.9.0 中，MTELargeChemicalReactor 仅运行 gt.recipe.largechemicalreactor
        // （RecipeMaps.multiblockChemicalReactorRecipes），其中已包含单方块配方的纯流体等价版本，
        // 并拒绝将流体单元放入输入总线的 gt.recipe.chemicalreactor 配方。切勿将
        // gt.recipe.chemicalreactor 额外挂到 LCR 上！
        if (mapId.contains("multismelter") || multi.getClass().getSimpleName().contains("MultiFurnace")
                || multi.getClass().getSimpleName().contains("SteamFurnaceMulti")) {
            extraMaps.add("gt.recipe.furnace");
            extraMaps.add("vanilla:furnace");
        }

        if (multi instanceof MTEElectricBlastFurnace furnace) {
            var layout = world == null ? null
                    : GtBlastFurnace.layout(controllerPos, gte.getFrontFacing(), furnace.getExtendedFacing());
            var scan = BlastFurnaceScan.read(layout, p -> GtBlastFurnace.read(world, p));
            scan.bind(controllerPos, gte.getMetaTileID(), StorageAccessConfig.get(), extraMaps);
            addFluidCapacity(world, scan.positions(MultiblockBinding.Kind.FLUID_IN), extraMaps);
            return scan.station(controllerPos, mapId, furnace.getLocalName(), gte.getMetaTileID(), serverFormed,
                    readIntField(furnace, "mHeatingCapacity", 0), extraMaps);
        }

        Set<BlockPos3> inBuses = new LinkedHashSet<>();
        Set<BlockPos3> outBuses = new LinkedHashSet<>();
        Set<BlockPos3> inHatches = new LinkedHashSet<>();
        Set<BlockPos3> outHatches = new LinkedHashSet<>();
        MultiblockPower power = new MultiblockPower();
        var rules = StorageAccessConfig.get();
        var manual = rules.binding(controllerPos);
        boolean auto = manual == null || manual.partial();
        var layout = GtStructurePorts.at(world, controllerPos, gte, multi);
        BlockPos3 maintHatchPos;
        if (layout != null) {
            // 客户端的列表可能只同步了一个仓。每个控制器独立认领符合本机结构的所有位置，包括共墙。
            maintHatchPos = layout.scan(power, (pos, port) -> {
                switch (port.kind()) {
                    case ITEM_IN -> inBuses.add(pos);
                    case ITEM_OUT -> outBuses.add(pos);
                    case FLUID_IN -> inHatches.add(pos);
                    case FLUID_OUT -> outHatches.add(pos);
                }
            });
        } else {
            maintHatchPos = scanLegacyHatches(world, gte, multi, controllerPos, primaryMap, auto, power,
                    inBuses, outBuses, inHatches, outHatches);
        }
        if (manual != null) {
            if (!bindingLive(world, controllerPos)) return null;
            manual.apply(MultiblockBinding.Kind.ITEM_IN, inBuses);
            manual.apply(MultiblockBinding.Kind.ITEM_OUT, outBuses);
            manual.apply(MultiblockBinding.Kind.FLUID_IN, inHatches);
            manual.apply(MultiblockBinding.Kind.FLUID_OUT, outHatches);
            extraMaps.add(MultiblockBinding.TAG + manual.encode());
        }
        if (auto) {
            for (var ports : List.of(inBuses, outBuses, inHatches, outHatches))
                ports.removeIf(p -> rules.ownedByOther(controllerPos, p));
        }
        if (maintHatchPos != null) {
            extraMaps.add("gt:maint=" + maintHatchPos.x + "," + maintHatchPos.y + "," + maintHatchPos.z);
        }
        addFluidCapacity(world, inHatches, extraMaps);

        // 至少需要一个输入总线/输入仓和一个输出总线/输出仓，才将该多方块视为可正常投产运行
        if ((inBuses.isEmpty() && inHatches.isEmpty()) || (outBuses.isEmpty() && outHatches.isEmpty())) {
            return null;
        }

        int effectiveTier = power.processingTier();
        String name = multi.getLocalName();
        if (name == null || name.isEmpty()) name = mapId;

        return WorldStation.gtMultiblock(
                controllerPos, mapId, name, effectiveTier, gte.getMetaTileID(),
                0, false, power.withSupply(extraMaps),
                new ArrayList<>(inBuses), new ArrayList<>(outBuses),
                new ArrayList<>(inHatches), new ArrayList<>(outHatches));
    }

    /** 未登记形状的扩展模组仍可读取其同步列表和机壳。 */
    private static BlockPos3 scanLegacyHatches(World world, IGregTechTileEntity gte, MTEMultiBlockBase multi,
                                               BlockPos3 controllerPos, RecipeMap<?> primaryMap, boolean auto,
                                               MultiblockPower power, Set<BlockPos3> inBuses, Set<BlockPos3> outBuses,
                                               Set<BlockPos3> inHatches, Set<BlockPos3> outHatches) {
        String mapId = primaryMap.unlocalizedName;
        BlockPos3 maintHatchPos = null;
        if (multi.mMaintenanceHatches != null) {
            for (IMetaTileEntity mh : multi.mMaintenanceHatches) {
                if (mh != null && mh.getBaseMetaTileEntity() != null) {
                    IGregTechTileEntity b = mh.getBaseMetaTileEntity();
                    maintHatchPos = new BlockPos3(b.getXCoord(), b.getYCoord(), b.getZCoord());
                    break;
                }
            }
        }

        // 1. 读取已直接填充的仓室列表（例如已同步或单人游戏环境）
        collectHatches(multi.mInputBusses, inBuses);
        collectHatches(multi.mOutputBusses, outBuses);
        collectHatches(multi.mInputHatches, inHatches);
        collectHatches(multi.mOutputHatches, outHatches);
        // GT++ 的蒸汽总线单独保存在基类里，标准列表可能只同步了蒸汽输入仓。
        String controllerClass = multi.getClass().getSimpleName();
        boolean steamBody = MultiblockEnvelopePolicy.steamBody(controllerClass);
        collectSteamBuses(multi, "mSteamInputs", inBuses);
        collectSteamBuses(multi, "mSteamOutputs", outBuses);
        if (steamBody) {
            for (var ports : List.of(inBuses, outBuses, inHatches, outHatches))
                ports.removeIf(p -> !validSteamPort(world, controllerPos, multi, p));
        }
        if (multi.mEnergyHatches != null) {
            for (MTEHatchEnergy hatch : multi.mEnergyHatches) {
                if (hatch == null || hatch.getBaseMetaTileEntity() == null) continue;
                IGregTechTileEntity base = hatch.getBaseMetaTileEntity();
                power.add(new BlockPos3(base.getXCoord(), base.getYCoord(), base.getZCoord()),
                        hatch.maxEUInput(), hatch.maxWorkingAmperesIn());
            }
        }
        boolean hasDirectHatches = !inBuses.isEmpty() || !outBuses.isEmpty()
                || !inHatches.isEmpty() || !outHatches.isEmpty();

        boolean checkCommonWall = auto
                && MultiblockEnvelopePolicy.hasKnownFootprint(controllerClass);
        boolean scanInputBus = MultiblockEnvelopePolicy.scanPort(hasDirectHatches, checkCommonWall || steamBody, inBuses.isEmpty());
        boolean scanOutputBus = MultiblockEnvelopePolicy.scanPort(hasDirectHatches, checkCommonWall || steamBody, outBuses.isEmpty());
        boolean scanInputHatch = MultiblockEnvelopePolicy.scanPort(hasDirectHatches, checkCommonWall, inHatches.isEmpty());
        boolean scanOutputHatch = MultiblockEnvelopePolicy.scanPort(hasDirectHatches, checkCommonWall, outHatches.isEmpty());
        boolean collectHatchesViaBfs = auto && (scanInputBus || scanOutputBus || scanInputHatch || scanOutputHatch);
        // 远程客户端可能只同步了输入输出仓。单独补扫能源仓，保持已绑定的物流仓不变。
        boolean scanPower = power.needsScan();

        // 蒸汽锤的上横梁与底座之间有空格，不能靠连通的机壳找总线。只补齐未同步的种类。
        if (world != null && steamBody && collectHatchesViaBfs) {
            int[] bounds = controllerBounds(controllerPos, gte, multi, primaryMap);
            var detected = Controller.scan("", gte.getMetaTileID(), bounds, pos -> {
                var port = portAt(world, pos);
                return port != null && validSteamPort(world, controllerPos, multi, pos) ? port : null;
            });
            detected.ports().forEach((pos, port) -> {
                switch (port.kind()) {
                    case ITEM_IN -> { if (scanInputBus) inBuses.add(pos); }
                    case ITEM_OUT -> { if (scanOutputBus) outBuses.add(pos); }
                    case FLUID_IN -> { if (scanInputHatch) inHatches.add(pos); }
                    case FLUID_OUT -> { if (scanOutputHatch) outHatches.add(pos); }
                }
            });
        }
        // 其他机型按相连机壳补查。电力可共用，物流仓优先按控制器的实际绑定处理。
        if (world != null && !steamBody) {
            net.minecraftforge.common.util.ForgeDirection ctrlFront = gte.getFrontFacing();
            int backX = (ctrlFront != null && ctrlFront.offsetY == 0) ? -ctrlFront.offsetX : 0;
            int backZ = (ctrlFront != null && ctrlFront.offsetY == 0) ? -ctrlFront.offsetZ : 0;
            int[] envelope = MultiblockEnvelopePolicy.computeEnvelopeBounds(
                    controllerPos.x, controllerPos.y, controllerPos.z,
                    backX, backZ, multi.getClass().getSimpleName(), mapId);
            // 只在找到候选仓时查找相邻控制器。蒸汽机器没有能源仓，不必为此扫描周围区块。
            MultiblockNeighbors nearbyOtherControllers = null;
            var frame = MultiblockNeighbors.BlastFrame.NOT_BLAST_FURNACE;

            Set<BlockPos3> visited = new HashSet<>();
            Queue<BlockPos3> q = new ArrayDeque<>();
            visited.add(controllerPos);
            q.add(controllerPos);

            while (!q.isEmpty() && visited.size() < 600) {
                BlockPos3 cur = q.poll();
                for (int[] d : DIRS6) {
                    BlockPos3 next = new BlockPos3(cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                    if (visited.contains(next)) continue;
                    if (!MultiblockEnvelopePolicy.isWithinEnvelope(envelope, next.x, next.y, next.z)) {
                        continue;
                    }
                    Block b = world.getBlock(next.x, next.y, next.z);
                    if (!isMultiblockStructureBlock(world, b, next)) continue;

                    visited.add(next);
                    q.add(next);

                    if (!collectHatchesViaBfs && !scanPower && !checkCommonWall) continue;

                    // 对挂载在该多方块结构上的仓室进行分类（跳过带虚拟槽位的 ME 输入/输出总线与仓室！）
                    TileEntity hte = world.getTileEntity(next.x, next.y, next.z);
                    if (hte instanceof IGregTechTileEntity) {
                        IMetaTileEntity hmte = ((IGregTechTileEntity) hte).getMetaTileEntity();
                        boolean energyHatch = hmte instanceof MTEHatchEnergy;
                        if (!collectHatchesViaBfs && !energyHatch && !checkCommonWall) continue;
                        if (nearbyOtherControllers == null) {
                            nearbyOtherControllers = findNearbyOtherMultiblockControllers(world, controllerPos, 7);
                        }
                        boolean transfersMaterials = !energyHatch && !(hmte instanceof MTEHatchMaintenance);
                        boolean shared = transfersMaterials && checkCommonWall
                                && nearbyOtherControllers.sharedWall(controllerPos, envelope, controllerClass, next);
                        if (!shared && nearbyOtherControllers.conflicts(controllerPos, next, transfersMaterials, frame)) continue;
                        if (energyHatch) {
                            MTEHatchEnergy hatch = (MTEHatchEnergy) hmte;
                            power.add(next, hatch.maxEUInput(), hatch.maxWorkingAmperesIn());
                            continue;
                        }
                        String hCls = hmte != null ? hmte.getClass().getSimpleName() : "";
                        boolean isMeHatch = hCls.endsWith("ME") || hCls.contains("BusME")
                                || hCls.contains("HatchInputME") || hCls.contains("HatchOutputME");
                        if (!isMeHatch && (hmte instanceof MTEHatchInputBus || hCls.contains("SteamBusInput"))) {
                            if (scanInputBus || shared) inBuses.add(next);
                        } else if (!isMeHatch && (hmte instanceof MTEHatchOutputBus || hCls.contains("SteamBusOutput"))) {
                            if (scanOutputBus || shared) outBuses.add(next);
                        } else if (!isMeHatch && (scanInputHatch || shared) && hmte instanceof MTEHatchInput) {
                            inHatches.add(next);
                        } else if (!isMeHatch && (scanOutputHatch || shared) && hmte instanceof MTEHatchOutput) {
                            outHatches.add(next);
                        } else if (hmte instanceof gregtech.api.metatileentity.implementations.MTEHatchMaintenance) {
                            if (maintHatchPos == null) {
                                maintHatchPos = next;
                            }
                        }
                    }
                }
            }
        }
        return maintHatchPos;
    }

    /**
     * 零 Minecraft 依赖的多方块结构三维包络盒与共墙总线防串台策略（FIX-073）：
     * <ul>
     *   <li>当控制器自身已携带非空仓室引用列表时，禁止通过连通外壳 BFS 并入隔壁共墙多方块的总线/仓室；</li>
     *   <li>在纯远程客户端回退扫描时，按控制器正面朝向精确约束每种常见多方块的宽度、纵深与高度包络。</li>
     * </ul>
     */
    public static final class MultiblockEnvelopePolicy {
        private MultiblockEnvelopePolicy() {}

        static boolean steamBody(String cls) {
            return "MTESteamAlloySmelter".equals(cls) || "MTESteamCompressor".equals(cls)
                    || "MTESteamForgeHammer".equals(cls);
        }

        static boolean steamPort(String cls, boolean legacy, int a, int b, int c) {
            if ("MTESteamForgeHammer".equals(cls)) {
                // StructureLib (2,5,1)，只允许 A 机壳位。底层伸到控制器前一格，锤头和中空处都不是仓室。
                int side = Math.abs(a), depth = Math.abs(c - 1);
                return switch (b) {
                    case 1 -> side <= 2 && depth <= 2 && side + depth < 4;
                    case 0 -> c == 0 && side == 1 || c == 1 && side >= 1 && side <= 2
                            || c == 2 && side <= 1;
                    case -1, -2, -3 -> c == 1 && side == 2;
                    case -4 -> c == 1 && side >= 1 && side <= 2 || depth == 1 && side == 0;
                    default -> false;
                };
            }
            if (Math.abs(a) > 1 || Math.abs(b) > 1 || c < 0) return false;
            if ("MTESteamCompressor".equals(cls) && !legacy) {
                return c == 1 || c == 6 || (c >= 2 && c <= 5 && b == 1);
            }
            if (c == 0) return a != 0 || b != 0;
            if (c == 3) return true;
            return c < 3 && (b != 0 || (legacy && a != 0));
        }

        static boolean hasKnownFootprint(String controllerType) {
            String cls = controllerType.toLowerCase(java.util.Locale.ROOT);
            return cls.equals("mtesteamalloysmelter") || cls.equals("mtesteamcompressor")
                    || cls.equals("mtesteamforgehammer") || cls.contains("distillationtower")
                    || cls.contains("pyrolyse") || cls.contains("oilcracker") || cls.contains("largechemicalreactor")
                    || cls.contains("vacuumfreezer") || cls.contains("implosion") || cls.contains("multifurnace");
        }

        static boolean scanPort(boolean anyBound, boolean exactFallback, boolean missing) {
            return missing && (exactFallback || shouldCollectHatchesViaBfs(anyBound));
        }

        // 高炉底座(dy=0)可装总线与输入/输出仓，顶层(dy=3)允许流体输出仓（烟道/排放仓）；线圈层(dy=1,2)不接仓室。
        public static boolean blastPortLayer(int dy, boolean fluidOutput) {
            return dy == 0 || (fluidOutput && dy == 3);
        }

        /** 无精确回退规则时，有绑定的机器不再吸纳周围仓室。 */
        public static boolean shouldCollectHatchesViaBfs(boolean hasDirectHatches) {
            return !hasDirectHatches;
        }

        /**
         * 计算多方块控制器的三维包络盒 {@code [minX, maxX, minY, maxY, minZ, maxZ]}。
         * {@code (backX, backZ)} 为从控制器正面指向结构腹地背侧的水平正交单位向量。
         */
        public static int[] computeEnvelopeBounds(int cx, int cy, int cz,
                                                  int backX, int backZ,
                                                  String controllerSimpleName,
                                                  String recipeMapId) {
            String cls = controllerSimpleName != null ? controllerSimpleName.toLowerCase(java.util.Locale.ROOT) : "";
            String map = recipeMapId != null ? recipeMapId.toLowerCase(java.util.Locale.ROOT) : "";
            int halfWidth = 3;
            int depthBack = 6;
            int minDy = -4;
            int maxDy = 8;

            if (cls.equals("mtesteamalloysmelter") || cls.equals("mtesteamcompressor")) {
                halfWidth = 1;
                depthBack = cls.equals("mtesteamcompressor") ? 6 : 3;
                minDy = -1;
                maxDy = 1;
            } else if (cls.equals("mtesteamforgehammer")) {
                // StructureLib buildPiece(2, 5, 1)，控制器在第二排，前面也能放总线。
                int centerX = cx + backX, centerZ = cz + backZ;
                return new int[]{centerX - 2, centerX + 2, cy - 1, cy + 5, centerZ - 2, centerZ + 2};
            } else if (cls.contains("electricblastfurnace") || map.contains("blastfurnace")) {
                halfWidth = 1;
                depthBack = 2;
                minDy = 0;
                maxDy = 3;
            } else if (cls.contains("distillationtower") || map.contains("distillationtower")) {
                halfWidth = 1;
                depthBack = 2;
                minDy = 0;
                maxDy = 12;
            } else if (cls.contains("pyrolyse") || map.contains("pyro")) {
                halfWidth = 2;
                depthBack = 4;
                minDy = 0;
                maxDy = 3;
            } else if (cls.contains("oilcracker") || map.contains("cracking")) {
                halfWidth = 2;
                depthBack = 2;
                minDy = -1;
                maxDy = 2;
            } else if (cls.contains("largechemicalreactor") || cls.contains("vacuumfreezer")
                    || cls.contains("implosion") || cls.contains("multifurnace")
                    || map.contains("multiblockchemicalreactor") || map.contains("vacuumfreezer")
                    || map.contains("implosion")) {
                halfWidth = 1;
                depthBack = 2;
                minDy = -2;
                maxDy = 3;
            }

            int minX, maxX, minZ, maxZ;
            if (backX != 0 && backZ == 0) {
                int endX = cx + backX * depthBack;
                minX = Math.min(cx, endX);
                maxX = Math.max(cx, endX);
                minZ = cz - halfWidth;
                maxZ = cz + halfWidth;
            } else if (backZ != 0 && backX == 0) {
                int endZ = cz + backZ * depthBack;
                minZ = Math.min(cz, endZ);
                maxZ = Math.max(cz, endZ);
                minX = cx - halfWidth;
                maxX = cx + halfWidth;
            } else {
                int r = Math.max(halfWidth, depthBack);
                minX = cx - r;
                maxX = cx + r;
                minZ = cz - r;
                maxZ = cz + r;
            }
            return new int[]{minX, maxX, cy + minDy, cy + maxDy, minZ, maxZ};
        }

        public static boolean isWithinEnvelope(int[] bounds, int x, int y, int z) {
            if (bounds == null || bounds.length < 6) return true;
            return x >= bounds[0] && x <= bounds[1]
                    && y >= bounds[2] && y <= bounds[3]
                    && z >= bounds[4] && z <= bounds[5];
        }
    }

    private static MultiblockNeighbors findNearbyOtherMultiblockControllers(World world, BlockPos3 selfPos, int rad) {
        MultiblockNeighbors others = new MultiblockNeighbors();
        for (int ox = -rad; ox <= rad; ox++) {
            for (int oy = -4; oy <= 4; oy++) {
                for (int oz = -rad; oz <= rad; oz++) {
                    if (ox == 0 && oy == 0 && oz == 0) continue;
                    int tx = selfPos.x + ox, ty = selfPos.y + oy, tz = selfPos.z + oz;
                    TileEntity te = world.getTileEntity(tx, ty, tz);
                    if (te instanceof IGregTechTileEntity) {
                        IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                        if (mte instanceof MTEMultiBlockBase && !(mte instanceof MTECleanroom)) {
                            MTEMultiBlockBase owner = (MTEMultiBlockBase) mte;
                            Set<BlockPos3> ports = new HashSet<>();
                            collectHatches(owner.mInputBusses, ports);
                            collectHatches(owner.mOutputBusses, ports);
                            collectSteamBuses(owner, "mSteamInputs", ports);
                            collectSteamBuses(owner, "mSteamOutputs", ports);
                            collectHatches(owner.mInputHatches, ports);
                            collectHatches(owner.mOutputHatches, ports);
                            collectHatches(owner.mEnergyHatches, ports);
                            var front = ((IGregTechTileEntity) te).getFrontFacing();
                            int bx = front != null && front.offsetY == 0 ? -front.offsetX : 0;
                            int bz = front != null && front.offsetY == 0 ? -front.offsetZ : 0;
                            int[] bounds = MultiblockEnvelopePolicy.computeEnvelopeBounds(
                                    tx, ty, tz, bx, bz, owner.getClass().getSimpleName(), "");
                            others.add(new BlockPos3(tx, ty, tz), bounds, ports, owner instanceof MTEElectricBlastFurnace,
                                    owner.getClass().getSimpleName());
                        }
                    }
                }
            }
        }
        return others;
    }

    static final class OutputFaces {
        private OutputFaces() {}

        // 方块同步只包含朝向。未知开关仅供端口预留，不能授权开箱。
        static boolean exports(ForgeDirection side, ForgeDirection front, ForgeDirection panel,
                               boolean enabled, boolean candidate, Boolean coverExport) {
            if (side == null || side == ForgeDirection.UNKNOWN) return false;
            if (coverExport != null) return coverExport;
            return side == front && (enabled || candidate && side != panel);
        }

        static boolean box(String type) {
            if (StationRegistry.StorageTilePolicy.excluded(type)) return false;
            String id = type.toLowerCase(java.util.Locale.ROOT);
            if (id.startsWith("appeng.") || id.contains("enderchest") || id.contains("enderstorage")
                    || id.contains("patternchest") || id.contains("decayableschest")) return false;
            return id.equals("ganymedes01.etfuturum.tileentities.tileentitybarrel")
                    || id.contains("chest") || id.contains("crate") || id.contains("strongbox")
                    || id.contains("cabinet") || id.contains("locker");
        }
    }

    /** 出口朝空气或普通实心方块时，货留在漏斗自己的五格里。未加载不能当作空气。 */
    private static BlockPos3 hopperOutlet(World world, BlockPos3 pos) {
        var face = ForgeDirection.getOrientation(world.getBlockMetadata(pos.x, pos.y, pos.z) & 7);
        if (face == ForgeDirection.UNKNOWN || face == ForgeDirection.UP) return null;
        var next = pos.offset(face.offsetX, face.offsetY, face.offsetZ);
        if (next.y < 0) return pos;
        if (!world.blockExists(next.x, next.y, next.z)) return null;
        var tile = world.getTileEntity(next.x, next.y, next.z);
        if (tile != null) return tile.isInvalid() ? null : next;
        var block = world.getBlock(next.x, next.y, next.z);
        return block != null && block.hasTileEntity(world.getBlockMetadata(next.x, next.y, next.z)) ? null : pos;
    }

    public static boolean transitHopper(World world, BlockPos3 pos, TileEntity tile) {
        return tile != null && tile.getClass() == net.minecraft.tileentity.TileEntityHopper.class
                && !pos.equals(hopperOutlet(world, pos));
    }

    static BlockPos3 outputDestination(World world, BlockPos3 pos) {
        return outlet(world, pos, null, false);
    }

    /** 只有一个终点时才可以把它当作唯一接收方。 */
    public static BlockPos3 outlet(World world, BlockPos3 pos, ForgeDirection travel, boolean fluid) {
        var ends = outlets(world, pos, travel, fluid);
        return ends.size() == 1 ? ends.get(0) : null;
    }

    /** 只读已加载的实际管线。每个管段展开一次，支路合流和环路不重复采样。
     * 连接只代表可能的去向，过滤覆盖板、库存变化及实收由具体动作核对。 */
    public static List<BlockPos3> outlets(World world, BlockPos3 start, ForgeDirection travel, boolean fluid) {
        if (world == null || start == null) return List.of();
        return trace(start, travel, (pos, from) -> {
            if (!world.blockExists(pos.x, pos.y, pos.z)) return null;
            var tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (tile == null || tile.isInvalid()) return null;
            if (PipeTransit.isPipe(tile)) return PipeTransit.through(tile, from, fluid);
            if (tile instanceof gregtech.api.metatileentity.BaseMetaPipeEntity pipe) {
                var meta = pipe.getMetaTileEntity();
                if (fluid ? !(meta instanceof gregtech.api.metatileentity.implementations.MTEFluidPipe)
                        : !(meta instanceof gregtech.api.metatileentity.implementations.MTEItemPipe)) return null;
                return connectedExits(pipe.mConnections, from);
            }
            if (!fluid && tile.getClass() == net.minecraft.tileentity.TileEntityHopper.class) {
                var next = hopperOutlet(world, pos);
                if (next == null) return null;
                if (!pos.equals(next)) return (int) ForgeDirection.getOrientation(world.getBlockMetadata(pos.x, pos.y, pos.z) & 7).flag;
            }
            return 0;
        });
    }

    // null 表示此路不通，0 为终点，其他值为可继续追踪的方向。
    static List<BlockPos3> trace(BlockPos3 start, ForgeDirection travel,
            java.util.function.BiFunction<BlockPos3, ForgeDirection, Integer> route) {
        record Hop(BlockPos3 pos, ForgeDirection travel) {}
        var pending = new ArrayDeque<Hop>();
        pending.add(new Hop(start, travel));
        var visited = new java.util.HashSet<BlockPos3>();
        var ends = new ArrayList<BlockPos3>();
        while (!pending.isEmpty()) {
            var hop = pending.removeFirst();
            var pos = hop.pos();
            if (visited.contains(pos)) continue;
            var exits = route.apply(pos, hop.travel());
            if (exits == null) continue;
            visited.add(pos);
            if (exits == 0) ends.add(pos);
            else for (var side : ForgeDirection.VALID_DIRECTIONS) if ((exits & side.flag) != 0)
                pending.addLast(new Hop(pos.offset(side.offsetX, side.offsetY, side.offsetZ), side));
        }
        return ends;
    }

    static Integer connectedExits(int mask, ForgeDirection travel) {
        if (travel == null || travel == ForgeDirection.UNKNOWN) return null;
        int inlet = travel.getOpposite().flag;
        int exits = mask & 63 & ~inlet;
        return (mask & inlet) == 0 || exits == 0 ? null : exits;
    }

    static ForgeDirection pipeExit(int mask, ForgeDirection travel) {
        var out = connectedExits(mask, travel);
        if (out == null || Integer.bitCount(out) != 1) return null;
        return ForgeDirection.getOrientation(Integer.numberOfTrailingZeros(out));
    }

    public static boolean dedicatedItemStorage(TileEntity tile) {
        return com.gtnhrts.compat.UnifiedStorageBridge.isGtDigitalChest(tile)
                || com.gtnhrts.compat.UnifiedStorageBridge.isJabbaBarrel(tile)
                || com.gtnhrts.compat.StorageDrawerBridge.isDrawerTile(tile);
    }

    static BlockPos3 itemOutputBox(World world, BlockPos3 source, ForgeDirection side, boolean exports) {
        var boxes = itemOutputBoxes(world, source, side, exports);
        return boxes.size() == 1 ? boxes.get(0) : null;
    }

    static List<BlockPos3> itemOutputBoxes(World world, BlockPos3 source, ForgeDirection side, boolean exports) {
        if (!exports && side != ForgeDirection.DOWN) return List.of();
        var start = source.offset(side.offsetX, side.offsetY, side.offsetZ);
        if (!exports && (!world.blockExists(start.x, start.y, start.z)
                || !(world.getTileEntity(start.x, start.y, start.z) instanceof net.minecraft.tileentity.TileEntityHopper)))
            return List.of();
        return outlets(world, start, side, false).stream().filter(p -> !source.equals(p)
                && itemEndpoint(world, p) != null).toList();
    }

    private static BlockPos3 itemEndpoint(World world, BlockPos3 pos) {
        var target = world.getTileEntity(pos.x, pos.y, pos.z);
        if (dedicatedItemStorage(target)) return pos;
        if (!(target instanceof net.minecraft.inventory.IInventory) || target.isInvalid()
                || target instanceof IGregTechTileEntity || target instanceof net.minecraft.tileentity.TileEntityFurnace)
            return null;
        if (target instanceof net.minecraft.tileentity.TileEntityChest
                || target.getClass() == net.minecraft.tileentity.TileEntityHopper.class
                || target instanceof net.minecraft.tileentity.TileEntityDropper
                && world.getBlock(pos.x, pos.y, pos.z) == net.minecraft.init.Blocks.dropper
                || OutputFaces.box(target.getClass().getName())) return pos;
        return null;
    }

    /** sourceSlot 为机械臂限定的来源槽（从 0 开始），-1 表示可取任意槽。 */
    public record Feeder(BlockPos3 pos, int sourceSlot) {}

    /** 沿唯一管路反查到搬运端。箱子紧贴机器、管道有连接，都不能单独证明搬运方向。 */
    public static List<Feeder> autoInputs(World world, BlockPos3 port, boolean fluid) {
        if (world == null || port == null || !world.blockExists(port.x, port.y, port.z)) return List.of();
        var result = new ArrayList<Feeder>();
        var target = world.getTileEntity(port.x, port.y, port.z);
        if (!(target instanceof IGregTechTileEntity gt) || target.isInvalid()) return List.of();
        for (var face : ForgeDirection.VALID_DIRECTIONS) {
            try {
                var direction = face;
                var pos = port.offset(face.offsetX, face.offsetY, face.offsetZ);
                var visited = new java.util.HashSet<BlockPos3>();
                while (visited.add(pos) && !port.equals(pos) && world.blockExists(pos.x, pos.y, pos.z)) {
                    var tile = world.getTileEntity(pos.x, pos.y, pos.z);
                    if (tile == null || tile.isInvalid()) break;
                    if (tile instanceof gregtech.api.metatileentity.BaseMetaPipeEntity pipe) {
                        var meta = pipe.getMetaTileEntity();
                        if (fluid ? !(meta instanceof gregtech.api.metatileentity.implementations.MTEFluidPipe)
                                : !(meta instanceof gregtech.api.metatileentity.implementations.MTEItemPipe)) break;
                        direction = pipeExit(pipe.mConnections, direction);
                        if (direction == null) break;
                        pos = pos.offset(direction.offsetX, direction.offsetY, direction.offsetZ);
                        continue;
                    }
                    if (fluid ? !com.gtnhrts.compat.UnifiedStorageBridge.isDisposalTank(world, pos)
                            : itemEndpoint(world, pos) == null) break;
                    var toMachine = direction.getOpposite();
                    boolean hopper = !fluid && tile instanceof net.minecraft.tileentity.TileEntityHopper
                            && pos.offset(toMachine.offsetX, toMachine.offsetY, toMachine.offsetZ)
                            .equals(hopperOutlet(world, pos));
                    int slot = visited.size() == 1 ? feedSlot(gt, face, false, fluid) : -2;
                    if (slot == -2 && tile instanceof IGregTechTileEntity source)
                        slot = feedSlot(source, toMachine, true, fluid);
                    if (hopper) {
                        // 优先填上方的大箱子，裸漏斗自身也可以暂存五格。
                        var above = pos.offset(0, 1, 0);
                        if (!port.equals(above) && world.blockExists(above.x, above.y, above.z)
                                && itemEndpoint(world, above) != null) result.add(new Feeder(above, -1));
                        result.add(new Feeder(pos, -1));
                    } else if (slot >= -1) result.add(new Feeder(pos, slot));
                    break;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 某一面没有同步覆盖板，继续看其余方向。
            }
        }
        return result;
    }

    private static int feedSlot(IGregTechTileEntity gt, ForgeDirection face, boolean export, boolean fluid) {
        if (!gt.hasCoverAtSide(face)) return -2;
        var cover = gt.getCoverAtSide(face);
        var mode = export ? TransferMode.EXPORT : TransferMode.IMPORT;
        if (fluid) return cover instanceof CoverPump pump && pump.getIOMode() == mode ? -1 : -2;
        if (cover instanceof CoverConveyor belt && belt.getIOMode() == mode) return -1;
        if (cover instanceof CoverArm arm && arm.isExport() == export)
            return Math.max(-1, (export ? arm.getInternalSlotId() : arm.getExternalSlotId()) - 1);
        return -2;
    }

    /** 尚未打开机器时的候选输出面。只用于预留端口和判断是否需要读取机器开关。 */
    public static List<BlockPos3> candidateOutputBoxes(World world, BlockPos3 machinePos) {
        return outputBoxes(world, machinePos, false, true);
    }

    /** 开箱前必须传入实际窗口同步的物品导出开关。带导出覆盖板的面和输出总线独立判断。 */
    public static List<BlockPos3> autoOutputBoxes(World world, BlockPos3 machinePos, boolean itemTransfer) {
        return outputBoxes(world, machinePos, itemTransfer, false);
    }

    private static List<BlockPos3> outputBoxes(World world, BlockPos3 machinePos, boolean itemTransfer, boolean scan) {
        if (world == null || machinePos == null
                || !world.blockExists(machinePos.x, machinePos.y, machinePos.z)) return List.of();
        try {
            TileEntity te = world.getTileEntity(machinePos.x, machinePos.y, machinePos.z);
            if (te instanceof net.minecraft.tileentity.TileEntityFurnace) {
                return itemOutputBoxes(world, machinePos, ForgeDirection.DOWN, false);
            }
            if (!GT_LOADED) return List.of();
            if (!(te instanceof IGregTechTileEntity gt) || te.isInvalid()) return List.of();
            IMetaTileEntity meta = gt.getMetaTileEntity();
            var machine = meta instanceof MTEBasicMachine basic ? basic : null;
            if (machine == null && !(meta instanceof MTEHatchOutputBus)
                    && (meta == null || !meta.getClass().getSimpleName().contains("SteamBusOutput"))) return List.of();
            var front = gt.getFrontFacing();
            var panel = machine == null ? null : machine.mMainFacing;
            boolean enabled = machine == null || (world.isRemote ? itemTransfer : machine.doesAutoOutput());
            boolean candidate = machine != null && world.isRemote && scan && !machine.isSteampowered();
            var boxes = new ArrayList<BlockPos3>(1);
            for (var side : ForgeDirection.VALID_DIRECTIONS) {
                Boolean coverExport = null;
                if (gt.hasCoverAtSide(side)) {
                    var cover = gt.getCoverAtSide(side);
                    if (cover instanceof CoverConveyor belt) coverExport = belt.getIOMode() == TransferMode.EXPORT;
                    else if (cover instanceof CoverArm arm) coverExport = arm.isExport();
                }
                for (var pos : itemOutputBoxes(world, machinePos, side,
                        OutputFaces.exports(side, front, panel, enabled, candidate, coverExport))) {
                    if (!boxes.contains(pos)) boxes.add(pos);
                }
            }
            return boxes;
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    private static void collectSteamBuses(Object controller, String name, Set<BlockPos3> dest) {
        Field field = ReflectionCache.findField(controller.getClass(), name);
        if (field == null) return;
        try {
            if (field.get(controller) instanceof List<?> buses) collectHatches(buses, dest);
        } catch (IllegalAccessException ignored) {
            // 未同步的列表交由客户端结构扫描补全。
        }
    }

    private static void collectHatches(List<?> hatches, Set<BlockPos3> dest) {
        if (hatches == null) return;
        for (Object hatch : hatches) {
            if (!(hatch instanceof IMetaTileEntity h)) continue;
            IGregTechTileEntity base = h.getBaseMetaTileEntity();
            if (base != null) {
                dest.add(new BlockPos3(base.getXCoord(), base.getYCoord(), base.getZCoord()));
            }
        }
    }

    private static void addFluidCapacity(World world, java.util.Collection<BlockPos3> inHatches, List<String> extraMaps) {
        if (!inHatches.isEmpty()) {
            int totalFlTanks = 0;
            int largestInputMb = 0;
            for (BlockPos3 hp : inHatches) {
                int cap = 1;
                TileEntity hte = world.getTileEntity(hp.x, hp.y, hp.z);
                if (hte instanceof IGregTechTileEntity) {
                    IMetaTileEntity hmte = ((IGregTechTileEntity) hte).getMetaTileEntity();
                    if (hmte instanceof MTEHatchInput hatch && !(hmte instanceof MTEHatchInputBus)) {
                        try {
                            largestInputMb = Math.max(largestInputMb, hatch.getCapacity());
                        } catch (LinkageError | RuntimeException ignored) {}
                    }
                    if (hmte != null && hmte.getClass().getSimpleName().contains("MultiInput")) {
                        try {
                            Method mMaxType = ReflectionCache.findMethod(hmte.getClass(), "getMaxType");
                            Object mt = mMaxType != null ? mMaxType.invoke(hmte) : null;
                            if (mt instanceof Number && ((Number) mt).intValue() > 1) {
                                cap = ((Number) mt).intValue();
                            }
                        } catch (Throwable ignored) {}
                    }
                }
                totalFlTanks += cap;
            }
            if (largestInputMb > 0) extraMaps.add("gt:fl_in_mb=" + largestInputMb);
            if (totalFlTanks > inHatches.size()) {
                extraMaps.add("gt:fl_in_cap=" + totalFlTanks);
            }
        }
    }

    private static boolean isMultiblockStructureBlock(World world, Block b, BlockPos3 pos) {
        if (b == null) return false;
        if (b instanceof IHeatingCoil) return true;
        String unloc = b.getUnlocalizedName();
        if (unloc != null) {
            String l = unloc.toLowerCase();
            if (l.contains("gt.blockcasings") || l.contains("gt.blockreinforced")
                    || l.contains("gt.blockconcretes") || l.contains("borosilicate")
                    || l.contains("blockglass") || l.contains("gtpp.block")) {
                return true;
            }
        }
        TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
        if (te instanceof IGregTechTileEntity) {
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            // 仅遍历仓室/消声仓/维护仓/能源仓，严禁蔓延串入相邻无关的单方块机器或其他多方块控制器！
            if (mte != null && !(mte instanceof MetaPipeEntity)
                    && !(mte instanceof MTEBasicMachine) && !(mte instanceof MTEMultiBlockBase)) {
                return true;
            }
        }
        return false;
    }

    /** 仅读取当前控制器实例自指定时间以来收到的 GT 界面状态。 */
    public static Integer controllerErrors(World world, BlockPos3 pos, long since) {
        if (!GT_LOADED || world == null || pos == null || !world.blockExists(pos.x, pos.y, pos.z)) return null;
        try {
            TileEntity tile = world.getTileEntity(pos.x, pos.y, pos.z);
            if (!(tile instanceof IGregTechTileEntity gt) || tile.isInvalid()
                    || !(gt.getMetaTileEntity() instanceof MTEMultiBlockBase multi)
                    || !(multi instanceof ControllerStatus status)) return null;
            long stamp = status.gtnhrts$statusTime();
            if (stamp != 0 && stamp - since >= 0) return multi.getErrorDisplayID();
        } catch (LinkageError | RuntimeException ignored) {}
        return null;
    }

    /** Read the preconfigured controller, never send a consumable imprint to an input bus. */
    public static boolean controllerRecipeReady(World world, BlockPos3 pos,
            com.gtnhrts.production.recipe.RecipeStep recipe) {
        if (!com.gtnhrts.production.recipe.RecipeStep.requiresControllerItem(recipe.machineId)) return true;
        if (recipe.controllerItems().isEmpty()) return false;
        try {
            if (!(world.getTileEntity(pos.x, pos.y, pos.z) instanceof IGregTechTileEntity gt)
                    || !(gt.getMetaTileEntity() instanceof MTEMultiBlockBase multi)) return false;
            if ("bw.recipe.cal".equalsIgnoreCase(recipe.machineId)) {
                Object imprint = multi.getClass().getMethod("getCircuitImprint").invoke(multi);
                if (imprint != null) {
                    var lookup = imprint.getClass().getMethod("findCircuitImprintByImprintStack", net.minecraft.item.ItemStack.class);
                    for (var choice : recipe.controllerItems()) if (imprint.equals(lookup.invoke(null, choice))) return true;
                    return false;
                }
            }
            var actual = multi.getControllerSlot();
            if (actual != null) for (var choice : recipe.controllerItems()) {
                if (actual.isItemEqual(choice) && net.minecraft.item.ItemStack.areItemStackTagsEqual(actual, choice)) return true;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {}
        return false;
    }

    public static Boolean confirmedStructure(World world, BlockPos3 pos, long since) {
        Integer errors = controllerErrors(world, pos, since);
        if (errors == null) return null;
        return (errors & ControllerStatus.STRUCTURE_ERROR) == 0;
    }

    /** 纯客户端模式：绝不窥探服务端蒸汽多方块的内部仓室列表。 */
    private static boolean isServerSteamMultiblockUnpressurized(World world, BlockPos3 pos, boolean active) {
        return false;
    }

    /** 方块事件中的开关缓存不能证明关闭原因，也不能授权对原本关闭的机器使用软锤。 */
    public static boolean isMultiblockWorkDisabled(World world, BlockPos3 controllerPos) {
        return false;
    }

    /** 缺失同步或仓室身份不符时不得消耗维修材料。 */
    public static boolean doesMultiblockNeedMaintenance(World world, BlockPos3 controllerPos, BlockPos3 maintPos) {
        Integer errors = controllerErrors(world, controllerPos, System.nanoTime() - 5_000_000_000L);
        return errors != null && (errors & ControllerStatus.MAINTENANCE_ERRORS) != 0
                && (errors & ControllerStatus.STRUCTURE_ERROR) == 0 && permittedMaintenanceHatch(world, controllerPos, maintPos);
    }

    public static boolean permittedMaintenanceHatch(World world, BlockPos3 controllerPos, BlockPos3 maintPos) {
        if (maintPos == null || !world.blockExists(maintPos.x, maintPos.y, maintPos.z)
                || !StorageAccessConfig.get().isMachinePartPermitted(maintPos, controllerPos)) return false;
        return world.getTileEntity(maintPos.x, maintPos.y, maintPos.z) instanceof IGregTechTileEntity gt
                && gt.getMetaTileEntity() instanceof MTEHatchMaintenance;
    }

    /**
     * 读取纯电力 GT5U 单方块加工机器（排除蒸汽动力机器、锅炉与发电机）客户端已同步的工艺输入流体槽流体注册名。
     */
    public static String getSingleblockInputFluidName(World world, BlockPos3 pos) {
        if (!GT_LOADED || world == null || pos == null) return null;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (isElectricSingleblockProcessMachine(mte)) {
                    MTEBasicMachine bm = (MTEBasicMachine) mte;
                    net.minecraftforge.fluids.FluidStack inFl = bm.mFluid != null ? bm.mFluid : bm.getFillableStack();
                    if (inFl != null && inFl.getFluid() != null && inFl.amount > 0) {
                        return inFl.getFluid().getName();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * 读取纯电力 GT5U 单方块加工机器（排除蒸汽动力机器动力蒸汽缓冲槽、锅炉水槽与发电机燃料槽）
     * 客户端已同步工艺输入流体槽内的 {@code fluidName} 毫桶数（mB，FIX-059）。
     */
    public static int getSingleblockInputFluidAmount(World world, BlockPos3 pos, String fluidName) {
        if (!GT_LOADED || world == null || pos == null || fluidName == null || fluidName.isEmpty()) return 0;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (isElectricSingleblockProcessMachine(mte)) {
                    MTEBasicMachine bm = (MTEBasicMachine) mte;
                    net.minecraftforge.fluids.FluidStack inFl = bm.mFluid != null ? bm.mFluid : bm.getFillableStack();
                    if (inFl != null && inFl.getFluid() != null && inFl.amount > 0
                            && fluidName.equalsIgnoreCase(inFl.getFluid().getName())) {
                        return inFl.amount;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /** 校验元方块实体是否为纯电力单方块加工机器（排除蒸汽机器动力蒸汽槽、锅炉与发电机）。 */
    private static boolean isElectricSingleblockProcessMachine(IMetaTileEntity mte) {
        if (!(mte instanceof MTEBasicMachine) || (mte instanceof MTEBasicMachineBronze)) {
            return false;
        }
        String cls = mte.getClass().getSimpleName();
        return !cls.startsWith("MTEBoiler") && !cls.contains("Generator");
    }

    /**
     * 当客户端 TileEntity 已同步时，从中读取输出储罐内 {@code fluidName} 流体的实时毫桶数（mB）。
     */
    public static int getSingleblockOutputFluidAmount(World world, BlockPos3 pos, String fluidName) {
        if (!GT_LOADED || world == null || pos == null || fluidName == null || fluidName.isEmpty()) return 0;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IGregTechTileEntity gte = (IGregTechTileEntity) te;
                IMetaTileEntity mte = gte.getMetaTileEntity();
                if (mte instanceof MTEBasicMachine) {
                    MTEBasicMachine bm = (MTEBasicMachine) mte;
                    int total = 0;
                    net.minecraftforge.fluids.FluidStack outFl = bm.mOutputFluid;
                    if (outFl != null && outFl.getFluid() != null && outFl.amount > 0
                            && fluidName.equalsIgnoreCase(outFl.getFluid().getName())) {
                        total += outFl.amount;
                    }
                    // 同时计入物品输出槽中以流体单元形式封装的流体产物（例如电解机产出的氧气/氢气单元）
                    int outStart = bm.getOutputSlot();
                    int outCount = bm.mOutputItems != null ? bm.mOutputItems.length : 1;
                    for (int i = 0; i < outCount; i++) {
                        net.minecraft.item.ItemStack st = gte.getStackInSlot(outStart + i);
                        if (st != null && st.stackSize > 0) {
                            net.minecraftforge.fluids.FluidStack cfs = ItemKeyAdapter.getContainedFluid(st);
                            if (cfs != null && cfs.getFluid() != null && cfs.amount > 0
                                    && fluidName.equalsIgnoreCase(cfs.getFluid().getName())) {
                                total += cfs.amount * st.stackSize;
                            }
                        }
                    }
                    return total;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /**
     * 读取 GT5U 单方块机器客户端 TileEntity 输出槽中当前存在的 {@code target} 物品数量。
     */
    public static int getSingleblockOutputItemCount(World world, BlockPos3 pos, ItemKey target) {
        if (!GT_LOADED || world == null || pos == null || target == null || target.isFluid()) return 0;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IGregTechTileEntity gte = (IGregTechTileEntity) te;
                IMetaTileEntity mte = gte.getMetaTileEntity();
                if (mte instanceof MTEBasicMachine) {
                    MTEBasicMachine bm = (MTEBasicMachine) mte;
                    int outStart = bm.getOutputSlot();
                    int outCount = bm.mOutputItems != null ? bm.mOutputItems.length : 1;
                    int total = 0;
                    for (int i = 0; i < outCount; i++) {
                        net.minecraft.item.ItemStack st = gte.getStackInSlot(outStart + i);
                        if (st != null && st.stackSize > 0
                                && ItemKeyAdapter.stackMatches(st, target)) {
                            total += st.stackSize;
                        }
                    }
                    return total;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /** 仅用于出发前估算旧产物的占位。开窗验货前不能将这些物品计入库存。 */
    public static List<ItemStack> visibleSingleblockOutputs(World world, BlockPos3 pos) {
        if (!GT_LOADED || world == null || pos == null) return List.of();
        try {
            if (!(world.getTileEntity(pos.x, pos.y, pos.z) instanceof IGregTechTileEntity tile)
                    || !(tile.getMetaTileEntity() instanceof MTEBasicMachine machine)) return List.of();
            int start = machine.getOutputSlot();
            int count = machine.mOutputItems == null ? 1 : machine.mOutputItems.length;
            var outputs = new ArrayList<ItemStack>();
            for (int i = 0; i < count; i++) {
                ItemStack stack = tile.getStackInSlot(start + i);
                if (stack != null && stack.stackSize > 0) outputs.add(stack.copy());
            }
            return outputs;
        } catch (RuntimeException | LinkageError unavailable) {
            return List.of();
        }
    }

    private static int readIntField(Object target, String name, int fallback) {
        return ReflectionCache.readIntField(target, name, fallback);
    }

    public static final class SlotLayout {
        public final int inputStart;
        public final int inputCount;
        public final int outputStart;
        public final int outputCount;
        public final int circuitSlot;
        public final int specialSlot;

        public SlotLayout(int inputStart, int inputCount, int outputStart, int outputCount,
                          int circuitSlot, int specialSlot) {
            this.inputStart = inputStart;
            this.inputCount = inputCount;
            this.outputStart = outputStart;
            this.outputCount = outputCount;
            this.circuitSlot = circuitSlot;
            this.specialSlot = specialSlot;
        }

        public boolean isInputSlot(int invIndex) {
            return inputCount > 0 && invIndex >= inputStart && invIndex < inputStart + inputCount;
        }

        public boolean isOutputSlot(int invIndex) {
            return outputCount > 0 && invIndex >= outputStart && invIndex < outputStart + outputCount;
        }
    }

    /** 玩家周围实时的蒸汽产能（L/t）与电力预算（EU/t + 电池缓存）快照。 */
    public static final class PowerBudget {
        public final int boilerCount;
        public final int activeBoilerCount;
        public final int ratedSteamGenLt;
        public final int activeSteamGenLt;
        public final int steamMachineCount;
        public final int ratedSteamDemandLt;
        public final int generatorCount;
        public final long ratedEuGenPerTick;
        public final long totalStoredEu;
        public final int electricMachineCount;
        public final long ratedEuDemandPerTick;
        public final List<String> details;
        /** 内部蒸汽缓存当前为 0 L 且处于未工作状态（未接管道或未增压）的蒸汽单方块机器坐标集合。 */
        public final java.util.Set<BlockPos3> unpressurizedSteamMachines;

        public PowerBudget(int boilerCount, int activeBoilerCount, int ratedSteamGenLt, int activeSteamGenLt,
                           int steamMachineCount, int ratedSteamDemandLt,
                           int generatorCount, long ratedEuGenPerTick, long totalStoredEu,
                           int electricMachineCount, long ratedEuDemandPerTick, List<String> details) {
            this(boilerCount, activeBoilerCount, ratedSteamGenLt, activeSteamGenLt,
                    steamMachineCount, ratedSteamDemandLt,
                    generatorCount, ratedEuGenPerTick, totalStoredEu,
                    electricMachineCount, ratedEuDemandPerTick, details, java.util.Collections.emptySet());
        }

        public PowerBudget(int boilerCount, int activeBoilerCount, int ratedSteamGenLt, int activeSteamGenLt,
                           int steamMachineCount, int ratedSteamDemandLt,
                           int generatorCount, long ratedEuGenPerTick, long totalStoredEu,
                           int electricMachineCount, long ratedEuDemandPerTick, List<String> details,
                           java.util.Set<BlockPos3> unpressurizedSteamMachines) {
            this.boilerCount = boilerCount;
            this.activeBoilerCount = activeBoilerCount;
            this.ratedSteamGenLt = ratedSteamGenLt;
            this.activeSteamGenLt = activeSteamGenLt;
            this.steamMachineCount = steamMachineCount;
            this.ratedSteamDemandLt = ratedSteamDemandLt;
            this.generatorCount = generatorCount;
            this.ratedEuGenPerTick = ratedEuGenPerTick;
            this.totalStoredEu = totalStoredEu;
            this.electricMachineCount = electricMachineCount;
            this.ratedEuDemandPerTick = ratedEuDemandPerTick;
            this.details = details;
            this.unpressurizedSteamMachines = unpressurizedSteamMachines != null
                    ? java.util.Collections.unmodifiableSet(unpressurizedSteamMachines)
                    : java.util.Collections.emptySet();
        }

        public static PowerBudget empty() {
            return new PowerBudget(0, 0, 0, 0, 0, 0, 0, 0L, 0L, 0, 0L, java.util.Collections.emptyList());
        }

        public String formatSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("STEAM: boilers=").append(boilerCount)
                    .append(" (active=").append(activeBoilerCount)
                    .append(") gen=").append(activeSteamGenLt).append("/").append(ratedSteamGenLt).append(" L/t")
                    .append(" | machines=").append(steamMachineCount)
                    .append(" peakDemand=").append(ratedSteamDemandLt).append(" L/t\n");
            sb.append("ELECTRIC: gens=").append(generatorCount)
                    .append(" ratedGen=").append(ratedEuGenPerTick).append(" EU/t")
                    .append(" stored=").append(totalStoredEu).append(" EU")
                    .append(" | machines=").append(electricMachineCount)
                    .append(" peakDemand=").append(ratedEuDemandPerTick).append(" EU/t\n");
            for (String d : details) {
                sb.append("  ").append(d).append("\n");
            }
            return sb.toString();
        }
    }

    /** 估算 GT 蒸汽单方块/多方块工作站的持续蒸汽消耗需求（L/t）。 */
    public static int estimateSteamDemandLt(WorldStation st) {
        return estimateSteamDemandLt(st, 0);
    }

    /**
     * 估算运行 {@code recipeEuPerTick} 配方时 GT 蒸汽工作站的真实持续蒸汽消耗（L/t）。
     * 青铜蒸汽单方块按 2 倍 EU/t 消耗蒸汽 L/t（如蒸汽炉 8 L/t、研磨机/压缩机 16 L/t、
     * 合金炉/锻造锤 32 L/t）；高压钢制蒸汽消耗为青铜的 2 倍；8 倍速蒸汽多方块最高约 64-128 L/t。
     */
    public static int estimateSteamDemandLt(WorldStation st, int recipeEuPerTick) {
        if (st == null) return 0;
        if (st.type == StationType.GT_MULTIBLOCK && isSteamMultiblockStation(st)) {
            int base = recipeEuPerTick > 0 ? recipeEuPerTick * 8 : 64;
            return Math.max(32, Math.min(128, base));
        }
        if (st.isHighPressureSteam()) {
            if (recipeEuPerTick > 0) {
                return Math.max(16, Math.min(64, recipeEuPerTick * 4));
            }
            return (st.machineId.contains("alloy") || st.machineId.contains("hammer")) ? 64 : 32;
        }
        if (st.isBronzeSteam()) {
            if (recipeEuPerTick > 0) {
                return Math.max(8, Math.min(32, recipeEuPerTick * 2));
            }
            if (st.machineId.contains("furnace")) return 8;
            return (st.machineId.contains("alloy") || st.machineId.contains("hammer")) ? 32 : 16;
        }
        return 0;
    }

    public static boolean isSteamMultiblockStation(WorldStation st) {
        return st != null && st.isSteamMultiblock();
    }

    /** 估算电力 GT 工作站的持续 EU/t 功率需求（蒸汽/原始时代/原版方块返回 0）。 */
    public static long estimateElectricDemandEuT(WorldStation st, int recipeEuPerTick) {
        if (st == null) return 0L;
        if (st.isBronzeSteam() || st.isHighPressureSteam() || isSteamMultiblockStation(st)) return 0L;
        if (st.type != StationType.GT_SINGLEBLOCK && st.type != StationType.GT_MULTIBLOCK) return 0L;
        if (recipeEuPerTick > 0) return recipeEuPerTick;
        if (st.tier >= 1) return 8L << (2 * Math.min(st.tier, 6));
        return 0L;
    }

    /**
     * 引擎级并发功率预算守卫（Bug #58）：确保 ProductionJob 并发派发的蒸汽机或电力机器数量
     * 绝不超出当前活跃锅炉 L/t 或发电机 EU/t 承受上限，防止跳电欠压导致配方无限中断重启，同时始终保证至少允许 1 台机器运行。
     */
    public static boolean canDispatchWithinPowerBudget(
            int runningSteamLt, int candidateSteamLt, int activeSteamGenLt, int ratedSteamGenLt,
            long runningEuT, long candidateEuT, long electricGenEuT, long electricStoredEu) {
        return WorldStation.canDispatchWithinPowerBudget(
                runningSteamLt, candidateSteamLt, activeSteamGenLt, ratedSteamGenLt,
                runningEuT, candidateEuT, electricGenEuT, electricStoredEu);
    }

    /** 从客户端 TileEntity 读取 GT 蒸汽单方块的实时内部蒸汽缓存（L）；若不可用或未同步则返回 -1。 */
    public static int readLiveSteamBufferLt(World clientWorld, BlockPos3 pos) {
        if (!GT_LOADED || clientWorld == null || pos == null) return -1;
        try {
            TileEntity te = clientWorld.getTileEntity(pos.x, pos.y, pos.z);
            if (!(te instanceof IGregTechTileEntity)) return -1;
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (!(mte instanceof MTEBasicMachineBronze)) return -1;
            net.minecraftforge.fluids.FluidTankInfo[] ti = mte.getTankInfo(net.minecraftforge.common.util.ForgeDirection.UNKNOWN);
            if (ti != null && ti.length > 0 && ti[0] != null && ti[0].fluid != null && ti[0].fluid.amount > 0) {
                return ti[0].fluid.amount;
            }
            return clientWorld.isRemote ? -1 : 0;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /**
     * 纯 Java 无头可测的 GT5u 蒸汽单方块机器排气口与客户端水箱未同步防误报策略（零 Minecraft / GT 类依赖，FIX-011）。
     */
    public static final class SteamMachinePolicy {
        private SteamMachinePolicy() {}

        /**
         * GT5U {@code MTEBasicMachineBronze.allowToCheckRecipe()} 中真实的蒸汽排气管口是 {@code gte.getFrontFacing()}
         * （即 WAILA 中的 {@code outputFacingSingleBlock} / {@code OVERLAY_PIPE_OUT}，普通扳手右键旋转），
         * 而 {@code mMainFacing} 是装饰性正面面板（{@code mainFacingSingleBlock}，{@code isLiquidInput(side) => side != mMainFacing}，潜行扳手旋转）！
         */
        public static int resolveExhaustVentOrdinal(int mainFacingOrdinal, int frontFacingOrdinal) {
            if (frontFacingOrdinal >= 0 && frontFacingOrdinal < 6) {
                return frontFacingOrdinal;
            }
            return -1;
        }

        /**
         * 精确对齐 {@code MTEBasicMachineBronze.allowToCheckRecipe()} 与 {@code MTEBasicMachine.cannotVentSteam()}：
         * 当排气面贴有覆盖板（{@code hasCoverAtSide}）、相邻格存在碰撞箱（{@code GTUtility.hasBlockHitBox}，含蒸汽管道/机器/实心块）
         * 或服务端已同步 {@code errorDisplayID & 64}（{@code mNeedsSteamVenting}）时判定排气口堵塞。
         */
        public static boolean isExhaustVentBlocked(boolean hasCoverOnVentSide,
                                                   boolean neighborHasCollisionHitBox,
                                                   int errorDisplayId) {
            return hasCoverOnVentSide || neighborHasCollisionHitBox || ((errorDisplayId & 64) != 0);
        }

        /**
         * 在 {@code WorldClient}（{@code isClientWorld == true}，含单人模式传入 {@code mc.theWorld}）下，
         * GT5U 单方块蒸汽机的 {@code getTankInfo()} 内部蒸汽缓冲 {@code buf} 在空闲时恒为 {@code 0}（未向客户端同步），
         * 严禁仅凭客户端 {@code buf <= 0 && !isActive} 将正常供气的蒸汽机误判为失压禁用！
         */
        public static boolean isSteamMachineUnpressurized(boolean isClientWorld,
                                                          int tankBufferMb,
                                                          boolean isActive,
                                                          boolean isPaused,
                                                          boolean isVentBlocked) {
            if (isPaused || isVentBlocked) {
                return true;
            }
            return !isClientWorld && tankBufferMb <= 0 && !isActive;
        }
    }

    /**
     * 检查某台 GT 蒸汽单方块机器是否确定无法使用（例如已暂停、排气口被堵死，或在内置服务端确认内部储罐为空）。
     * <p>Bug #18 / #19：绝不可仅仅因为锅炉额定持续产气量低于 32/64 L/t 就禁用蒸汽合金炉或蒸汽锻造锤 ——
     * GT 蒸汽机自带 16,000 L 内部蒸汽储罐，且可能由铁路（Railcraft）锅炉、蒸汽储罐或远处管道供气；
     * 多机并发数量仍由 {@link #canDispatchWithinPowerBudget} 统一管控。
     */
    public static boolean isSteamMachineUnderpowered(WorldStation st, PowerBudget budget) {
        if (st == null || budget == null) return false;
        int demand = estimateSteamDemandLt(st);
        if (demand <= 0) return false;
        return WorldStation.isSteamMachineUnderpoweredPure(st, budget.ratedSteamGenLt, budget.unpressurizedSteamMachines);
    }

    /** 扫描 工作范围内已加载的客户端区块，统计 GT 锅炉、发电机、电池箱及用电器。 */
    public static PowerBudget inspectPowerBudget(World clientWorld, BlockPos3 center, WorkChunks range) {
        if (!GT_LOADED || clientWorld == null || center == null) return PowerBudget.empty();
        World world = clientWorld;
        boolean pureClient = world.isRemote;

        int boilers = 0, activeBoilers = 0, ratedSteamGen = 0, activeSteamGen = 0;
        int steamMachines = 0, steamDemand = 0;
        int gens = 0, elecMachines = 0;
        long euGen = 0L, storedEu = 0L, euDemand = 0L;
        List<String> details = new ArrayList<>();
        java.util.Set<BlockPos3> unpressurizedSteam = new java.util.HashSet<>();

        try {
            for (var cell : range.cells(center)) {
                var chunk = StationRegistry.loadedStorageChunk(world, cell.blockX(), center.y, cell.blockZ());
                if (chunk == null) continue;
                @SuppressWarnings("unchecked")
                java.util.Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                    if (!range.contains(center, p)) continue;
                    if (!(te instanceof IGregTechTileEntity)) {
                        // Bug #18/#19：在供能预算中一并识别铁路（Railcraft）锅炉与蒸汽储罐！
                        String teCls = te.getClass().getSimpleName();
                        if (teCls.contains("TileBoilerFirebox")) {
                            boilers++;
                            activeBoilers++;
                            ratedSteamGen += 180;
                            activeSteamGen += 180;
                        } else if (te instanceof net.minecraftforge.fluids.IFluidHandler) {
                            try {
                                net.minecraftforge.fluids.FluidTankInfo[] infos =
                                        ((net.minecraftforge.fluids.IFluidHandler) te).getTankInfo(net.minecraftforge.common.util.ForgeDirection.UNKNOWN);
                                if (infos != null) {
                                    for (net.minecraftforge.fluids.FluidTankInfo info : infos) {
                                        if (info != null && info.fluid != null && info.fluid.amount >= 1000
                                                && info.fluid.getFluid() != null
                                                && info.fluid.getFluid().getName() != null
                                                && info.fluid.getFluid().getName().toLowerCase(java.util.Locale.ROOT).contains("steam")) {
                                            ratedSteamGen += 64;
                                            activeSteamGen += 64;
                                            break;
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                        continue;
                    }
                    IGregTechTileEntity gte = (IGregTechTileEntity) te;
                    IMetaTileEntity mte = gte.getMetaTileEntity();
                    if (mte == null) continue;
                    String cls = mte.getClass().getSimpleName();
                    int mteId = gte.getMetaTileID();

                    // 1. GT 锅炉（单方块锅炉、热力锅炉、GT++ 锅炉以及大型多方块锅炉）
                    if (cls.startsWith("MTEBoiler") || cls.startsWith("MTELargeBoiler")
                            || cls.startsWith("MTEThermalBoiler") || cls.startsWith("MTEAdvancedBoiler")) {
                        boilers++;
                        int rate = ratedBoilerSteamLt(cls, mteId);
                        ratedSteamGen += rate;
                        int temp = readIntField(mte, "mTemperature", 20);
                        int steamAmt = readBoilerSteamAmount(mte);
                        int waterAmt = readBoilerWaterAmount(mte);
                        // 在纯客户端下，锅炉内部水量与温度未同步，因此依据 gte.isActive() 判断工作状态。
                        boolean hasWater = pureClient || cls.startsWith("MTELargeBoiler") || waterAmt > 0;
                        boolean active = (temp >= 100 || gte.isActive()) && hasWater;
                        if (active) {
                            activeBoilers++;
                            activeSteamGen += rate;
                        }
                        if (details.size() < 40) {
                            String alert = (temp >= 100 && !cls.startsWith("MTELargeBoiler") && waterAmt < 500)
                                    ? " [!!!LOW_WATER_ALERT!!!]" : "";
                            String fullPipeNote = (temp >= 450 && steamAmt >= 12000) ? " [FULL_OR_CHECK_PIPE]" : "";
                            details.add("BOILER " + mte.getLocalName() + "@" + p
                                    + " rate=" + rate + "L/t temp=" + temp + "C water=" + waterAmt + "L steam=" + steamAmt + "L" + alert + fullPipeNote);
                        }
                        continue;
                    }

                    // 2. GT 蒸汽机器
                    if (mte instanceof MTEBasicMachineBronze) {
                        steamMachines++;
                        boolean hp = cls.toLowerCase(java.util.Locale.ROOT).contains("steel");
                        String mapName = ((MTEBasicMachine) mte).getRecipeMap() != null
                                ? ((MTEBasicMachine) mte).getRecipeMap().unlocalizedName : "";
                        int dem = hp
                                ? ((mapName.contains("alloy") || mapName.contains("hammer")) ? 64 : 32)
                                : ((mapName.contains("alloy") || mapName.contains("hammer")) ? 32 : 16);
                        steamDemand += dem;
                        int buf = 0;
                        try {
                            net.minecraftforge.fluids.FluidTankInfo[] ti = mte.getTankInfo(net.minecraftforge.common.util.ForgeDirection.UNKNOWN);
                            if (ti != null && ti.length > 0 && ti[0] != null && ti[0].fluid != null) {
                                buf = ti[0].fluid.amount;
                            }
                        } catch (Throwable ignored) {}
                        boolean paused = false;
                        if (!pureClient) {
                            try {
                                paused = !gte.isAllowedToWork();
                            } catch (Throwable ignored) {}
                        }
                        boolean ventBlocked = false;
                        try {
                            // 解析真实蒸汽排气口朝向（gte.getFrontFacing()，而非装饰性正面 mMainFacing）
                            net.minecraftforge.common.util.ForgeDirection mainF = ((MTEBasicMachine) mte).mMainFacing;
                            net.minecraftforge.common.util.ForgeDirection frontF = gte.getFrontFacing();
                            int ventOrd = SteamMachinePolicy.resolveExhaustVentOrdinal(
                                    mainF != null ? mainF.ordinal() : -1,
                                    frontF != null ? frontF.ordinal() : -1);
                            net.minecraftforge.common.util.ForgeDirection vf = (ventOrd >= 0 && ventOrd < 6)
                                    ? net.minecraftforge.common.util.ForgeDirection.getOrientation(ventOrd)
                                    : net.minecraftforge.common.util.ForgeDirection.UNKNOWN;
                            boolean hasCover = false;
                            boolean hasHitBox = false;
                            if (vf != null && vf != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) {
                                // 排气面贴有 GT 覆盖板同样会阻断蒸汽排放
                                try {
                                    hasCover = gte.hasCoverAtSide(vf);
                                } catch (Throwable ignored) {}
                                int vx = p.x + vf.offsetX, vy = p.y + vf.offsetY, vz = p.z + vf.offsetZ;
                                // 精确对齐 MTEBasicMachineBronze.allowToCheckRecipe()：使用 GTUtility.hasBlockHitBox 检测管道/机器/方块遮挡！
                                if (!world.isAirBlock(vx, vy, vz)) {
                                    try {
                                        hasHitBox = gregtech.api.util.GTUtility.hasBlockHitBox(world, vx, vy, vz);
                                    } catch (Throwable t) {
                                        net.minecraft.block.Block vb = world.getBlock(vx, vy, vz);
                                        hasHitBox = vb != null && vb.getMaterial().blocksMovement();
                                    }
                                }
                            }
                            // 结合服务端同步的错误位掩码（bit 64 = mNeedsSteamVenting）综合判定排气口是否堵塞
                            int errId = 0;
                            try {
                                errId = ((MTEBasicMachine) mte).getErrorDisplayID();
                            } catch (Throwable ignored) {}
                            ventBlocked = SteamMachinePolicy.isExhaustVentBlocked(hasCover, hasHitBox, errId);
                        } catch (Throwable ignored) {}
                        // 客户端世界（world.isRemote）下空闲蒸汽机内部储罐不同步恒为 0，委托策略类屏蔽客户端空罐假阳性误报
                        if (SteamMachinePolicy.isSteamMachineUnpressurized(
                                pureClient || world.isRemote, buf, gte.isActive(), paused, ventBlocked)) {
                            unpressurizedSteam.add(p);
                        }
                        if (details.size() < 40) {
                            String flags = (paused ? " [PAUSED]" : "") + (ventBlocked ? " [VENT_BLOCKED]" : "");
                            details.add("STEAM_MACHINE " + mte.getLocalName() + "@" + p
                                    + " need=" + dem + "L/t buf=" + buf + "L active=" + gte.isActive() + flags);
                        }
                        continue;
                    }

                    // 3. GT 发电机 / 调试电源 / 电池箱 / 动力仓
                    if (cls.contains("Generator") || cls.contains("Turbine") || cls.contains("HatchDynamo")
                            || cls.contains("BatteryBuffer") || cls.contains("Transformer")
                            || cls.contains("CreativeEnergy") || cls.contains("DebugPower")
                            || cls.contains("InfinityEnergy")) {
                        long outV = gte.getOutputVoltage();
                        long outA = gte.getOutputAmperage();
                        long stEu = gte.getStoredEU();
                        if (cls.contains("DebugPower") || cls.contains("CreativeEnergy")) {
                            try {
                                Class<?> mteCls = mte.getClass();
                                Method mActV = ReflectionCache.findMethod(mteCls, "getActualVoltage");
                                Method mAmp = ReflectionCache.findMethod(mteCls, "getAmperage");
                                Method mProd = ReflectionCache.findMethod(mteCls, "isProducing");
                                boolean prod = mProd != null && Boolean.TRUE.equals(mProd.invoke(mte));
                                if (prod && mActV != null && mAmp != null) {
                                    long av = ((Number) mActV.invoke(mte)).longValue();
                                    long aa = ((Number) mAmp.invoke(mte)).longValue();
                                    if (av > 0) {
                                        outV = av;
                                        outA = Math.max(1L, aa);
                                    }
                                }
                            } catch (Throwable ignored) {}
                        }
                        storedEu += stEu;
                        if (!cls.contains("BatteryBuffer") && !cls.contains("Transformer")) {
                            gens++;
                            euGen += outV * Math.max(1L, outA);
                        }
                        if (details.size() < 40) {
                            details.add("POWER " + mte.getLocalName() + "@" + p
                                    + " out=" + outV + "x" + outA + "EU/t stored=" + stEu + "EU");
                        }
                        continue;
                    }

                    // 4. GT 电力单方块用电器
                    if (mte instanceof MTEBasicMachine && gte.getInputVoltage() > 0) {
                        elecMachines++;
                        long inV = gte.getInputVoltage();
                        euDemand += inV;
                        storedEu += gte.getStoredEU();
                        boolean paused = false;
                        if (!pureClient) {
                            try {
                                paused = !gte.isAllowedToWork();
                            } catch (Throwable ignored) {}
                        }
                        if (paused) {
                            unpressurizedSteam.add(p);
                            if (details.size() < 40) {
                                details.add("ELECTRIC_MACHINE " + mte.getLocalName() + "@" + p + " [PAUSED]");
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[PowerBudget] Inspection error: {}", t.getMessage());
        }

        return new PowerBudget(boilers, activeBoilers, ratedSteamGen, activeSteamGen,
                steamMachines, steamDemand, gens, euGen, storedEu, elecMachines, euDemand, details, unpressurizedSteam);
    }

    private static int ratedBoilerSteamLt(String cls, int metaTileId) {
        if (cls.contains("LargeBoilerTungstenSteel")) return 4000;
        if (cls.contains("LargeBoilerTitanium")) return 2000;
        if (cls.contains("LargeBoilerSteel")) return 1200;
        if (cls.contains("LargeBoilerBronze")) return 800;
        if (cls.contains("SolarSteel") || metaTileId == 114) return 18;
        if (cls.contains("Lava") || metaTileId == 102) return 30;
        if (cls.contains("Steel") || metaTileId == 101) return 15;
        if (cls.contains("Solar") || metaTileId == 105) return 6;
        return 6; // 小型燃煤锅炉（120 L/s = 6 L/t）
    }

    private static int readBoilerSteamAmount(Object mte) {
        if (mte == null) return 0;
        try {
            Field f = findFieldRecursive(mte.getClass(), "mSteam");
            if (f != null) {
                Object v = f.get(mte);
                if (v instanceof net.minecraftforge.fluids.FluidStack) {
                    return ((net.minecraftforge.fluids.FluidStack) v).amount;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    public static int readBoilerWaterAmount(Object mte) {
        if (mte == null) return 0;
        try {
            Field f = findFieldRecursive(mte.getClass(), "mFluid");
            if (f != null) {
                Object v = f.get(mte);
                if (v instanceof net.minecraftforge.fluids.FluidStack) {
                    return ((net.minecraftforge.fluids.FluidStack) v).amount;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /**
     * 收集指定区块内危险 GT5U 方块的压缩 (x,y,z) 坐标，确保自动寻路时绝不会踩上
     * 高温/深冷流体管道（蒸汽/岩浆/熔融金属/深冷液）、裸露带电导线或正在喷气的蒸汽排气口（#71）。
     */
    public static java.util.Set<Long> collectHazardousTilePositions(World clientWorld,
                                                                    java.util.Collection<net.minecraft.world.chunk.Chunk> chunks) {
        return collectHazardousTilePositions(clientWorld, chunks, null);
    }

    public static java.util.Set<Long> collectHazardousTilePositions(World clientWorld,
            java.util.Collection<net.minecraft.world.chunk.Chunk> chunks, java.util.Set<Long> flightObstacles) {
        return collectHazardousTilePositions(clientWorld, chunks, flightObstacles, HazardPolicy.UNPROTECTED);
    }

    public static java.util.Set<Long> collectHazardousTilePositions(World clientWorld,
            java.util.Collection<net.minecraft.world.chunk.Chunk> chunks, java.util.Set<Long> flightObstacles,
            HazardPolicy protection) {
        if (!GT_LOADED || clientWorld == null || chunks == null || chunks.isEmpty()) {
            return java.util.Collections.emptySet();
        }
        java.util.Set<Long> hazards = new java.util.HashSet<>();
        try {
            for (net.minecraft.world.chunk.Chunk chunk : chunks) {
                if (chunk == null || !chunk.isChunkLoaded) continue;
                @SuppressWarnings("unchecked")
                java.util.Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                for (TileEntity te : tes) {
                    if (te == null || te.isInvalid()) continue;
                    // 1. 高温/深冷流体管道与无绝缘裸电线
                    if (te instanceof gregtech.api.metatileentity.BaseMetaPipeEntity) {
                        IMetaTileEntity mte = ((gregtech.api.metatileentity.BaseMetaPipeEntity) te).getMetaTileEntity();
                        if (mte instanceof gregtech.api.metatileentity.implementations.MTEFluidPipe) {
                            gregtech.api.metatileentity.implementations.MTEFluidPipe pipe =
                                    (gregtech.api.metatileentity.implementations.MTEFluidPipe) mte;
                            // 客户端不一定同步管内流体。飞行时给管壁留距离，不改变步行时的空管判定。
                            var contents = HazardPolicy.Pipe.NORMAL;
                            if (pipe.mFluids != null) {
                                for (var fluid : pipe.mFluids) contents = includeFluid(contents, fluid);
                            }
                            contents = includeFluid(contents, pipe.getFluid());
                            long pos = packBlockPos(te.xCoord, te.yCoord, te.zCoord);
                            if (flightObstacles != null && protection.avoidPipeInFlight(contents)) flightObstacles.add(pos);
                            if (protection.dangerousPipe(contents)) hazards.add(pos);
                        } else if (mte instanceof gregtech.api.metatileentity.implementations.MTECable) {
                            if (protection.dangerousCable(((gregtech.api.metatileentity.implementations.MTECable) mte).mInsulated)) {
                                long pos = packBlockPos(te.xCoord, te.yCoord, te.zCoord);
                                if (flightObstacles != null) flightObstacles.add(pos);
                                hazards.add(pos);
                            }
                        }
                        continue;
                    }
                    // 2. 活跃 GT 蒸汽机器排气口朝向的目标格（避开滚烫的蒸汽喷流！）
                    if (te instanceof IGregTechTileEntity) {
                        IGregTechTileEntity gte = (IGregTechTileEntity) te;
                        IMetaTileEntity mte = gte.getMetaTileEntity();
                        if (mte instanceof MTEBasicMachineBronze && protection.dangerousHeat(gte.isActive())) {
                            net.minecraftforge.common.util.ForgeDirection vf = gte.getFrontFacing();
                            if (vf != null && vf != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) {
                                hazards.add(packBlockPos(te.xCoord + vf.offsetX, te.yCoord + vf.offsetY, te.zCoord + vf.offsetZ));
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return hazards;
    }

    private static HazardPolicy.Pipe includeFluid(HazardPolicy.Pipe contents, net.minecraftforge.fluids.FluidStack fs) {
        if (fs == null || fs.amount <= 0 || fs.getFluid() == null) return contents;
        return contents.include(fs.getFluid().getTemperature(fs), fs.getFluid().getName());
    }

    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    /** 判断给定物品栈是否已在格雷科技 {@code CoverRegistry} 中注册为合法的机器/管道覆盖板（如电动泵、传送带、机械臂、太阳能板、金属板等）。 */
    public static boolean isGregTechCoverItem(ItemStack stack) {
        if (!GT_LOADED || stack == null || stack.getItem() == null) return false;
        try {
            return gregtech.api.covers.CoverRegistry.isCover(stack);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 判断当前交互是否为手持胶带（{@code craftingDuctTape}）对多方块维护仓正面执行免潜行一键维修（胶带虽注册在覆盖板表中，但维修维护仓绝不能潜行贴成装饰板）。 */
    public static boolean isMaintenanceDuctTapeRepair(TileEntity te, ItemStack stack) {
        if (!GT_LOADED || !(te instanceof IGregTechTileEntity) || stack == null || stack.getItem() == null) {
            return false;
        }
        try {
            IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
            if (!(mte instanceof gregtech.api.metatileentity.implementations.MTEHatchMaintenance)) {
                return false;
            }
            return gregtech.api.util.GTOreDictUnificator.isItemStackInstanceOf(stack, "craftingDuctTape");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 查询格雷科技 {@code IGregTechTileEntity} 的指定朝向面当前是否已安装覆盖板。 */
    public static boolean hasGregTechCoverAtSide(TileEntity te, net.minecraftforge.common.util.ForgeDirection side) {
        if (!GT_LOADED || !(te instanceof IGregTechTileEntity)
                || side == null || side == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) {
            return false;
        }
        try {
            return ((IGregTechTileEntity) te).hasCoverAtSide(side);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 调用格雷科技原版九宫格切分规则计算点击面及局部命中偏移对应的目标覆盖板/扳手作用面。 */
    public static net.minecraftforge.common.util.ForgeDirection resolveGregTechWrenchingSide(
            net.minecraftforge.common.util.ForgeDirection clickedFace, float hitX, float hitY, float hitZ) {
        if (!GT_LOADED || clickedFace == null || clickedFace == net.minecraftforge.common.util.ForgeDirection.UNKNOWN) {
            return net.minecraftforge.common.util.ForgeDirection.UNKNOWN;
        }
        try {
            return gregtech.api.util.GTUtility.determineWrenchingSide(clickedFace, hitX, hitY, hitZ);
        } catch (Throwable ignored) {
            return clickedFace;
        }
    }

    private static Field findFieldRecursive(Class<?> c, String name) {
        return ReflectionCache.findField(c, name);
    }
}
