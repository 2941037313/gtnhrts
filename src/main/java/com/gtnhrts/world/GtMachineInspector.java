package com.gtnhrts.world;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.recipe.RecipeStep;
import cpw.mods.fml.common.Loader;
import gregtech.api.interfaces.ICleanroomReceiver;
import gregtech.api.interfaces.IHeatingCoil;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEBasicMachineBronze;
import gregtech.api.metatileentity.implementations.MTEHatchEnergy;
import gregtech.api.metatileentity.implementations.MTEHatchInput;
import gregtech.api.metatileentity.implementations.MTEHatchInputBus;
import gregtech.api.metatileentity.implementations.MTEHatchOutput;
import gregtech.api.metatileentity.implementations.MTEHatchOutputBus;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import gregtech.api.recipe.RecipeMap;
import gregtech.common.tileentities.machines.multi.MTECleanroom;
import gregtech.common.tileentities.machines.multi.MTEElectricBlastFurnace;
import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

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
 * Guarded GT5-Unofficial TileEntity inspector supporting Singleblocks, Multiblocks (EBF, LCR, DT, etc.),
 * pure client-side structural hatch discovery, EBF coil heat computation, and Cleanroom detection.
 */
public final class GtMachineInspector {
    private static final boolean GT_LOADED = Loader.isModLoaded("gregtech");
    private static final int[][] DIRS6 = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    /**
     * Thread-safe reflection handle cache with negative-lookup sentinels so per-tick machine &amp; boiler
     * polling never re-walks superclass hierarchies or re-throws {@link NoSuchFieldException} /
     * {@link NoSuchMethodException} on missing fields/methods. Zero Minecraft class dependencies.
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

    /** Fast O(1) check whether {@code te} is any GregTech TileEntity (singleblock, multiblock, hatch, pipe). */
    public static boolean isGregTechTileEntity(TileEntity te) {
        if (!GT_LOADED || te == null) return false;
        try {
            return te instanceof IGregTechTileEntity;
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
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
     * Detects Cleanroom interior bounding boxes {@code [minX, minY, minZ, maxX, maxY, maxZ]}
     * around any {@link MTECleanroom} controller (pure client-side compatible!).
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
            // Client-side fallback: scan ceiling Plascrete/Filter casings outward from Cleanroom controller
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
            // Primitive direct-GUI multiblocks: Coke Oven (slot 0 in, slot 1 out) & Bricked Blast Furnace (slots 0..2 in, 3..5 out)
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

    public static boolean isMachineActive(TileEntity te) {
        if (!GT_LOADED || te == null) return false;
        try {
            if (!(te instanceof IGregTechTileEntity)) return false;
            IGregTechTileEntity gte = (IGregTechTileEntity) te;
            return gte.isActive() || gte.getProgress() > 0;
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
    }

    private static WorldStation inspectInternal(World world, TileEntity te, BlockPos3 pos) {
        if (!(te instanceof IGregTechTileEntity)) return null;
        IGregTechTileEntity gte = (IGregTechTileEntity) te;
        IMetaTileEntity mte = gte.getMetaTileEntity();

        // 1. GT5u Singleblock Machine
        if (mte instanceof MTEBasicMachine) {
            MTEBasicMachine basic = (MTEBasicMachine) mte;
            RecipeMap<?> map = basic.getRecipeMap();
            if (map == null || map.unlocalizedName == null || map.unlocalizedName.isEmpty()) {
                return null;
            }
            int tier = Math.max(1, basic.mTier);
            List<String> singleExtras = new ArrayList<>();
            if (basic instanceof MTEBasicMachineBronze) {
                tier = 1; // Bronze/Steel steam machines process LV-tier (<= 32 EU/t) recipes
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
            // Bug #97b + #125: Record exact physical item input & output slot counts so 6-slot HV Mixers never accept
            // 7+ input recipes (e.g. 27x Energetic Alloy Dust) and 1-slot LV/MV Macerators never accept slot 1+ byproducts!
            int inSlots = Math.max(1, basic.mInputSlotCount);
            singleExtras.add("gt:in_slots=" + inSlots);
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

        // 1b. Primitive direct-GUI multiblocks (Coke Oven & Bricked Blast Furnace):
        //     No input/output bus hatches — items are loaded directly into the controller GUI like a singleblock!
        //     Bug #81: Verify multiblock is actually FORMED before registering so half-built controllers never stall!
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

        // 2. GT5u Multiblock Controller (EBF, LCR, Distillation Tower, Oil Cracker, Pyrolyse Oven, Vacuum Freezer, etc.)
        if (mte instanceof MTEMultiBlockBase && !(mte instanceof MTECleanroom)) {
            return inspectMultiblock(world, gte, (MTEMultiBlockBase) mte, pos);
        }

        return null;
    }

    /**
     * Checks whether a primitive direct-GUI GT5u multiblock (BBF or Coke Oven) is genuinely formed (#81)
     * using pure-client active state and 3D brick-shell verification.
     */
    private static boolean isPrimitiveMultiblockFormed(World world, IGregTechTileEntity gte,
                                                       IMetaTileEntity mte, BlockPos3 pos, String mteCls) {
        if (gte.isActive()) return true;
        // Pure-client structural check (works identically in singleplayer and remote multiplayer servers)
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
            int expectedBricks = isBbf ? 32 : 25;
            int foundBricks = 0;
            for (int y = yMin; y <= yMax; y++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        int bx = cx + dx, bz = cz + dz;
                        if (bx == pos.x && y == pos.y && bz == pos.z) continue;
                        if (dx == 0 && dz == 0 && y >= pos.y) {
                            if (!world.isAirBlock(bx, y, bz)) return false;
                            continue;
                        }
                        net.minecraft.block.Block b = world.getBlock(bx, y, bz);
                        String rn = b != null ? cpw.mods.fml.common.registry.GameData.getBlockRegistry().getNameForObject(b) : "";
                        int meta = world.getBlockMetadata(bx, y, bz);
                        if (isBbf && "gregtech:gt.blockcasings4".equals(rn) && meta == 15) {
                            foundBricks++;
                        } else if (!isBbf && "gregtech:gt.blockcasings12".equals(rn) && meta == 0) {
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

    private static WorldStation inspectMultiblock(World world, IGregTechTileEntity gte,
                                                  MTEMultiBlockBase multi, BlockPos3 controllerPos) {
        RecipeMap<?> primaryMap = multi.getRecipeMap();
        if (primaryMap == null || primaryMap.unlocalizedName == null || primaryMap.unlocalizedName.isEmpty()) {
            return null;
        }
        // Bug #92: Verify server-side mMachine == true (when integrated server is accessible) so unformed
        // multiblocks are never dispatched jobs, and detect unpressurized Steam multiblocks (e.g. inward-facing Steam Hatch)!
        Boolean serverFormed = readServerMultiblockFormed(world, controllerPos);
        if (Boolean.FALSE.equals(serverFormed) && !gte.isActive()) {
            return null;
        }
        boolean steamMultiUnpressurized = isServerSteamMultiblockUnpressurized(world, controllerPos, gte.isActive());

        String mapId = primaryMap.unlocalizedName;
        List<String> extraMaps = new ArrayList<>();
        if (steamMultiUnpressurized) {
            extraMaps.add("gt:underpowered");
        }
        // Batch Fix #38: In GTNH 2.9.0, MTELargeChemicalReactor ONLY runs gt.recipe.largechemicalreactor
        // (RecipeMaps.multiblockChemicalReactorRecipes), which already includes fluid-form equivalents of
        // singleblock recipes and rejects cell-in-item-bus gt.recipe.chemicalreactor recipes. Do NOT add
        // gt.recipe.chemicalreactor to LCR!
        if (mapId.contains("multismelter") || multi.getClass().getSimpleName().contains("MultiFurnace")
                || multi.getClass().getSimpleName().contains("SteamFurnaceMulti")) {
            extraMaps.add("gt.recipe.furnace");
            extraMaps.add("vanilla:furnace");
        }

        Set<BlockPos3> inBuses = new LinkedHashSet<>();
        Set<BlockPos3> outBuses = new LinkedHashSet<>();
        Set<BlockPos3> inHatches = new LinkedHashSet<>();
        Set<BlockPos3> outHatches = new LinkedHashSet<>();
        List<MTEHatchEnergy> energyHatches = new ArrayList<>();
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

        // 1. Read any directly populated hatch lists (e.g., synced/singleplayer)
        collectHatches(multi.mInputBusses, inBuses);
        collectHatches(multi.mOutputBusses, outBuses);
        collectHatches(multi.mInputHatches, inHatches);
        collectHatches(multi.mOutputHatches, outHatches);
        if (multi.mEnergyHatches != null) {
            energyHatches.addAll(multi.mEnergyHatches);
        }

        // 2. Pure client-side 3D structure BFS over adjacent GT casing/coil/hatch blocks
        int bestCoilHeat = 0;
        if (world != null) {
            Set<BlockPos3> visited = new HashSet<>();
            Queue<BlockPos3> q = new ArrayDeque<>();
            visited.add(controllerPos);
            q.add(controllerPos);

            while (!q.isEmpty() && visited.size() < 600) {
                BlockPos3 cur = q.poll();
                for (int[] d : DIRS6) {
                    BlockPos3 next = new BlockPos3(cur.x + d[0], cur.y + d[1], cur.z + d[2]);
                    if (visited.contains(next)) continue;
                    if (Math.abs(next.x - controllerPos.x) > 12
                            || Math.abs(next.y - controllerPos.y) > 14
                            || Math.abs(next.z - controllerPos.z) > 12) {
                        continue;
                    }
                    Block b = world.getBlock(next.x, next.y, next.z);
                    if (!isMultiblockStructureBlock(world, b, next)) continue;

                    visited.add(next);
                    q.add(next);

                    // Check coil heat for EBF
                    if (b instanceof IHeatingCoil) {
                        try {
                            int meta = world.getBlockMetadata(next.x, next.y, next.z);
                            int h = (int) ((IHeatingCoil) b).getCoilHeat(meta).getHeat();
                            if (h > bestCoilHeat) bestCoilHeat = h;
                        } catch (Throwable ignored) {}
                    }

                    // Classify hatches attached to this multiblock structure (skip ME phantom-slot buses/hatches!)
                    TileEntity hte = world.getTileEntity(next.x, next.y, next.z);
                    if (hte instanceof IGregTechTileEntity) {
                        IMetaTileEntity hmte = ((IGregTechTileEntity) hte).getMetaTileEntity();
                        String hCls = hmte != null ? hmte.getClass().getSimpleName() : "";
                        boolean isMeHatch = hCls.endsWith("ME") || hCls.contains("BusME")
                                || hCls.contains("HatchInputME") || hCls.contains("HatchOutputME");
                        if (!isMeHatch && (hmte instanceof MTEHatchInputBus || hCls.contains("SteamBusInput"))) {
                            inBuses.add(next);
                        } else if (!isMeHatch && (hmte instanceof MTEHatchOutputBus || hCls.contains("SteamBusOutput"))) {
                            outBuses.add(next);
                        } else if (!isMeHatch && hmte instanceof MTEHatchInput) {
                            inHatches.add(next);
                        } else if (!isMeHatch && hmte instanceof MTEHatchOutput) {
                            outHatches.add(next);
                        } else if (hmte instanceof MTEHatchEnergy) {
                            MTEHatchEnergy eh = (MTEHatchEnergy) hmte;
                            if (!energyHatches.contains(eh)) {
                                energyHatches.add(eh);
                            }
                        } else if (hmte instanceof gregtech.api.metatileentity.implementations.MTEHatchMaintenance) {
                            if (maintHatchPos == null) {
                                maintHatchPos = next;
                            }
                        }
                    }
                }
            }
        }
        if (maintHatchPos != null) {
            extraMaps.add("gt:maint=" + maintHatchPos.x + "," + maintHatchPos.y + "," + maintHatchPos.z);
        }
        if (!inHatches.isEmpty()) {
            int totalFlTanks = 0;
            for (BlockPos3 hp : inHatches) {
                int cap = 1;
                TileEntity hte = world.getTileEntity(hp.x, hp.y, hp.z);
                if (hte instanceof IGregTechTileEntity) {
                    IMetaTileEntity hmte = ((IGregTechTileEntity) hte).getMetaTileEntity();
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
            if (totalFlTanks > inHatches.size()) {
                extraMaps.add("gt:fl_in_cap=" + totalFlTanks);
            }
        }

        // Require at least one input bus/hatch and one output bus/hatch to treat multiblock as operational
        if ((inBuses.isEmpty() && inHatches.isEmpty()) || (outBuses.isEmpty() && outHatches.isEmpty())) {
            return null;
        }

        // Compute effective voltage tier from attached energy hatches (GT5u: 2x HV hatches -> EV tier!)
        int maxSingleTier = 1;
        long totalEuPerTick = 0;
        for (MTEHatchEnergy eh : energyHatches) {
            long v = Math.max(8L, eh.maxEUInput());
            long amps = Math.max(1L, eh.maxAmperesIn());
            totalEuPerTick += v * amps;
            int t = RecipeStep.euToTier((int) Math.min(Integer.MAX_VALUE, v));
            if (t > maxSingleTier) maxSingleTier = t;
        }
        int effectiveTier = energyHatches.size() >= 2
                ? Math.max(maxSingleTier, RecipeStep.euToTier((int) Math.min(Integer.MAX_VALUE, totalEuPerTick)))
                : maxSingleTier;

        // Compute EBF heat capacity (coils + 100K per tier above MV)
        int heatCapacity = 0;
        if (multi instanceof MTEElectricBlastFurnace) {
            int mHeat = readIntField(multi, "mHeatingCapacity", 0);
            if (mHeat > 0) {
                heatCapacity = mHeat;
            } else if (bestCoilHeat > 0) {
                heatCapacity = bestCoilHeat + 100 * Math.max(0, effectiveTier - 2);
            } else {
                heatCapacity = 1801;
            }
        }

        String name = multi.getLocalName();
        if (name == null || name.isEmpty()) name = mapId;

        return WorldStation.gtMultiblock(
                controllerPos, mapId, name, effectiveTier, gte.getMetaTileID(),
                heatCapacity, false, extraMaps,
                new ArrayList<>(inBuses), new ArrayList<>(outBuses),
                new ArrayList<>(inHatches), new ArrayList<>(outHatches));
    }

    private static void collectHatches(List<? extends IMetaTileEntity> hatches, Set<BlockPos3> dest) {
        if (hatches == null) return;
        for (IMetaTileEntity h : hatches) {
            if (h == null) continue;
            IGregTechTileEntity base = h.getBaseMetaTileEntity();
            if (base != null) {
                dest.add(new BlockPos3(base.getXCoord(), base.getYCoord(), base.getZCoord()));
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
            // Traverse hatches/mufflers/maintenance/energy, do NOT bleed into unrelated singleblock machines or other controllers!
            if (mte != null && !(mte instanceof MTEBasicMachine) && !(mte instanceof MTEMultiBlockBase)) {
                return true;
            }
        }
        return false;
    }

    /** Pure-client mode: never peeks into server worlds (multiblocks verified via 3D structure BFS). */
    private static Boolean readServerMultiblockFormed(World world, BlockPos3 pos) {
        return null;
    }

    /** Pure-client mode: never peeks into server-side Steam Multiblock internal hatch lists. */
    private static boolean isServerSteamMultiblockUnpressurized(World world, BlockPos3 pos, boolean active) {
        return false;
    }

    /**
     * Pure-client mode: returns false (server-only {@code isAllowedToWork()} is not synced to client TileEntities).
     */
    public static boolean isMultiblockWorkDisabled(World world, BlockPos3 controllerPos) {
        return false;
    }

    /**
     * Pure-client mode: returns false (server-only maintenance flags are not synced to client TileEntities).
     */
    public static boolean doesMultiblockNeedMaintenance(World world, BlockPos3 controllerPos, BlockPos3 maintPos) {
        return false;
    }

    /**
     * Reads live output-tank amount (mB) of {@code fluidName} from the client TileEntity when synced.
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
                    // Also count cell-packaged fluid outputs in item output slots (e.g. Electrolyzer Oxygen/Hydrogen Cell)
                    int outStart = bm.getOutputSlot();
                    int outCount = bm.mOutputItems != null ? bm.mOutputItems.length : 1;
                    for (int i = 0; i < outCount; i++) {
                        net.minecraft.item.ItemStack st = gte.getStackInSlot(outStart + i);
                        if (st != null && st.stackSize > 0) {
                            net.minecraftforge.fluids.FluidStack cfs = com.gtnhrts.recipe.ItemKeyAdapter.getContainedFluid(st);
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
     * Reads the count of {@code target} currently present in a GT5u singleblock's client TileEntity output slots.
     */
    public static int getSingleblockOutputItemCount(World world, BlockPos3 pos, com.gtnhrts.recipe.ItemKey target) {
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
                                && com.gtnhrts.recipe.ItemKeyAdapter.stackMatches(st, target)) {
                            total += st.stackSize;
                        }
                    }
                    return total;
                }
            }
        } catch (Throwable ignored) {}
        return 0;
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

    /** Real-time Steam (L/t) and EU (EU/t + stored buffer) power budget snapshot around the player. */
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
        /** Positions of Steam singleblock machines whose internal steam buffer is currently 0 L and inactive (unpiped/unpressurized). */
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

    /** Estimates continuous Steam demand (L/t) of a GT Steam singleblock/multiblock station. */
    public static int estimateSteamDemandLt(WorldStation st) {
        return estimateSteamDemandLt(st, 0);
    }

    /**
     * Estimates real continuous Steam demand (L/t) of a GT Steam station running a recipe at {@code recipeEuPerTick}.
     * Bronze Steam singleblocks consume 2x EU/t as Steam L/t (e.g. Furnace 8 L/t, Macerator/Compressor 16 L/t,
     * Alloy Smelter/Forge Hammer 32 L/t); High-Pressure Steel Steam consumes 2x Bronze; 8x Steam Multiblocks up to 64-128 L/t.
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
        if (st == null || st.type != StationType.GT_MULTIBLOCK) return false;
        if (st.metaTileId >= 31041 && st.metaTileId <= 31100) return true;
        String n = st.displayName != null ? st.displayName.toLowerCase(java.util.Locale.ROOT) : "";
        return n.contains("steam ") || n.contains("蒸汽");
    }

    /** Estimates continuous EU/t demand of an electric GT station (0 for Steam/Primitive/Vanilla). */
    public static long estimateElectricDemandEuT(WorldStation st, int recipeEuPerTick) {
        if (st == null) return 0L;
        if (st.isBronzeSteam() || st.isHighPressureSteam() || isSteamMultiblockStation(st)) return 0L;
        if (st.type != StationType.GT_SINGLEBLOCK && st.type != StationType.GT_MULTIBLOCK) return 0L;
        if (recipeEuPerTick > 0) return recipeEuPerTick;
        if (st.tier >= 1) return 8L << (2 * Math.min(st.tier, 6));
        return 0L;
    }

    /**
     * Engine-level concurrency budget guard (Bug #58): ensures ProductionJob never dispatches extra
     * concurrent Steam or Electric machines past live Boiler L/t or Generator EU/t capacity, preventing
     * brownouts and endless Steam/EU recipe restarts while always permitting at least 1 active machine.
     */
    public static boolean canDispatchWithinPowerBudget(
            int runningSteamLt, int candidateSteamLt, int activeSteamGenLt, int ratedSteamGenLt,
            long runningEuT, long candidateEuT, long electricGenEuT, long electricStoredEu) {
        return WorldStation.canDispatchWithinPowerBudget(
                runningSteamLt, candidateSteamLt, activeSteamGenLt, ratedSteamGenLt,
                runningEuT, candidateEuT, electricGenEuT, electricStoredEu);
    }

    /** Reads live internal Steam buffer (L) of a GT Steam singleblock from client TE, or -1 if unavailable/unsynced. */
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
     * Checks whether a GT Steam singleblock is definitively unusable (e.g. paused, exhaust vent blocked,
     * or verified empty buffer on integrated server).
     * <p>Bug #18 / #19: NEVER disable a Steam Alloy Smelter or Forge Hammer merely because continuous
     * rated boiler L/t is below 32/64 L/t — GT Steam machines carry a 16,000 L internal steam tank and
     * may be fed by Railcraft boilers, steam tanks, or distant boilers connected via pipes. Multi-machine
     * concurrency is still governed by {@link #canDispatchWithinPowerBudget}.
     */
    public static boolean isSteamMachineUnderpowered(WorldStation st, PowerBudget budget) {
        if (st == null || budget == null) return false;
        int demand = estimateSteamDemandLt(st);
        if (demand <= 0) return false;
        return WorldStation.isSteamMachineUnderpoweredPure(st, budget.ratedSteamGenLt, budget.unpressurizedSteamMachines);
    }

    /** Scans loaded client chunks around {@code center} for GT Boilers, Generators, Battery Buffers, and Consumers. */
    public static PowerBudget inspectPowerBudget(World clientWorld, BlockPos3 center, int radius) {
        if (!GT_LOADED || clientWorld == null || center == null) return PowerBudget.empty();
        World world = clientWorld;
        boolean pureClient = world.isRemote;

        int rSq = radius * radius;
        int chunkRad = (radius >> 4) + 1;
        int pcx = center.x >> 4;
        int pcz = center.z >> 4;

        int boilers = 0, activeBoilers = 0, ratedSteamGen = 0, activeSteamGen = 0;
        int steamMachines = 0, steamDemand = 0;
        int gens = 0, elecMachines = 0;
        long euGen = 0L, storedEu = 0L, euDemand = 0L;
        List<String> details = new ArrayList<>();
        java.util.Set<BlockPos3> unpressurizedSteam = new java.util.HashSet<>();

        try {
            for (int dx = -chunkRad; dx <= chunkRad; dx++) {
                for (int dz = -chunkRad; dz <= chunkRad; dz++) {
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                    net.minecraft.world.chunk.Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                    if (chunk == null || !chunk.isChunkLoaded) continue;
                    @SuppressWarnings("unchecked")
                    java.util.Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                    for (TileEntity te : tes) {
                        if (te == null || te.isInvalid()) continue;
                        BlockPos3 p = new BlockPos3(te.xCoord, te.yCoord, te.zCoord);
                        if (p.distSq(center) > rSq) continue;
                        if (!(te instanceof IGregTechTileEntity)) {
                            // Bug #18/#19: Also recognize Railcraft boilers & Steam storage tanks in power budget!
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

                        // 1. GT Boilers (singleblock, thermal, GT++, & large multiblock)
                        if (cls.startsWith("MTEBoiler") || cls.startsWith("MTELargeBoiler")
                                || cls.startsWith("MTEThermalBoiler") || cls.startsWith("MTEAdvancedBoiler")) {
                            boilers++;
                            int rate = ratedBoilerSteamLt(cls, mteId);
                            ratedSteamGen += rate;
                            int temp = readIntField(mte, "mTemperature", 20);
                            int steamAmt = readBoilerSteamAmount(mte);
                            int waterAmt = readBoilerWaterAmount(mte);
                            // On pure client, internal boiler water/temperature is not synced; rely on gte.isActive().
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

                        // 2. GT Steam Machines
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
                                net.minecraftforge.common.util.ForgeDirection vf = gte.getFrontFacing();
                                if (vf != null && vf != net.minecraftforge.common.util.ForgeDirection.UNKNOWN) {
                                    int vx = p.x + vf.offsetX, vy = p.y + vf.offsetY, vz = p.z + vf.offsetZ;
                                    // GT5u Steam exhaust vents are blocked by ANY non-air solid/machine block (BlockMachines returns isOpaqueCube=false!) (#69b)
                                    if (!world.isAirBlock(vx, vy, vz)) {
                                        net.minecraft.block.Block vb = world.getBlock(vx, vy, vz);
                                        if (vb != null && vb.getMaterial().blocksMovement()) {
                                            ventBlocked = true;
                                        }
                                    }
                                }
                            } catch (Throwable ignored) {}
                            if ((!pureClient && buf <= 0 && !gte.isActive()) || paused || ventBlocked) {
                                unpressurizedSteam.add(p);
                            }
                            if (details.size() < 40) {
                                String flags = (paused ? " [PAUSED]" : "") + (ventBlocked ? " [VENT_BLOCKED]" : "");
                                details.add("STEAM_MACHINE " + mte.getLocalName() + "@" + p
                                        + " need=" + dem + "L/t buf=" + buf + "L active=" + gte.isActive() + flags);
                            }
                            continue;
                        }

                        // 3. GT Electric Generators / Debug Power Generators / Battery Buffers / Dynamos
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

                        // 4. GT Electric Singleblock Consumers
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
        return 6; // Small Coal Boiler (120 L/s = 6 L/t)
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
     * Collects packed (x,y,z) positions of hazardous GT5u blocks inside the given chunks so Baritone never steps
     * onto hot/cryogenic fluid pipes (Steam/Lava/Molten/Cryo), uninsulated live wires, or active steam vents (#71).
     */
    public static java.util.Set<Long> collectHazardousTilePositions(World clientWorld,
                                                                    java.util.Collection<net.minecraft.world.chunk.Chunk> chunks) {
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
                    // 1. Hot/Cryogenic Fluid Pipes & Uninsulated Cables
                    if (te instanceof gregtech.api.metatileentity.BaseMetaPipeEntity) {
                        IMetaTileEntity mte = ((gregtech.api.metatileentity.BaseMetaPipeEntity) te).getMetaTileEntity();
                        if (mte instanceof gregtech.api.metatileentity.implementations.MTEFluidPipe) {
                            gregtech.api.metatileentity.implementations.MTEFluidPipe pipe =
                                    (gregtech.api.metatileentity.implementations.MTEFluidPipe) mte;
                            boolean hotOrCryo = false;
                            if (pipe.mFluids != null) {
                                for (net.minecraftforge.fluids.FluidStack fs : pipe.mFluids) {
                                    if (isHazardousPipeFluid(fs)) {
                                        hotOrCryo = true;
                                        break;
                                    }
                                }
                            }
                            if (!hotOrCryo && isHazardousPipeFluid(pipe.getFluid())) {
                                hotOrCryo = true;
                            }
                            if (hotOrCryo) {
                                hazards.add(packBlockPos(te.xCoord, te.yCoord, te.zCoord));
                            }
                        } else if (mte instanceof gregtech.api.metatileentity.implementations.MTECable) {
                            if (!((gregtech.api.metatileentity.implementations.MTECable) mte).mInsulated) {
                                hazards.add(packBlockPos(te.xCoord, te.yCoord, te.zCoord));
                            }
                        }
                        continue;
                    }
                    // 2. Active GT Steam Machine Exhaust Vent tile (avoids scalding steam puffs!)
                    if (te instanceof IGregTechTileEntity) {
                        IGregTechTileEntity gte = (IGregTechTileEntity) te;
                        IMetaTileEntity mte = gte.getMetaTileEntity();
                        if (mte instanceof MTEBasicMachineBronze && gte.isActive()) {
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

    private static boolean isHazardousPipeFluid(net.minecraftforge.fluids.FluidStack fs) {
        if (fs == null || fs.amount <= 0 || fs.getFluid() == null) return false;
        net.minecraftforge.fluids.Fluid fl = fs.getFluid();
        int temp = fl.getTemperature(fs);
        if (temp >= 350 || temp <= 220) return true;
        String name = fl.getName() != null ? fl.getName().toLowerCase(java.util.Locale.ROOT) : "";
        return name.contains("steam") || name.contains("lava") || name.contains("molten") || name.contains("plasma");
    }

    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    private static Field findFieldRecursive(Class<?> c, String name) {
        return ReflectionCache.findField(c, name);
    }
}
