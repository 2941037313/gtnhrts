package com.rtsforeman.legacy.building.projection;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.world.BlockPos3;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.IIcon;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 从 GTNH StructureLib / GT5u {@code IConstructable} 多方块控制器及内置铁路（Railcraft）多方块模板中
 * 提取完整的 3D 多方块结构，方便玩家在放置任何方块之前预先浏览、旋转，
 * 并整套打包合成与自动建造整座多方块机器。
 */
public final class MultiblockStructureExtractor {
    private MultiblockStructureExtractor() {}

    /** 本地化多方块投影分组名称前缀（中文 `"多方块: "` / 英文 `"Multiblock: "`）。 */
    public static String multiblockGroupPrefix() {
        return RtsI18n.zhEn("多方块: ", "Multiblock: ");
    }

    /** 相对于朝北（NORTH）控制器原点 `(0, 0, 0)` 的单个结构方块需求。 */
    public static final class BlockSpec {
        public final int dx;
        public final int dy;
        public final int dz;
        public final String registryId;
        public final int meta;
        public final String displayName;
        public final boolean isController;
        public final boolean isOptionalHatch;
        public final boolean facesUp;

        public BlockSpec(int dx, int dy, int dz, String registryId, int meta, String displayName,
                         boolean isController, boolean isOptionalHatch) {
            this(dx, dy, dz, registryId, meta, displayName, isController, isOptionalHatch, false);
        }

        private BlockSpec(int dx, int dy, int dz, String registryId, int meta, String displayName,
                          boolean isController, boolean isOptionalHatch, boolean facesUp) {
            this.facesUp = facesUp;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.registryId = registryId == null ? "" : registryId;
            this.meta = meta;
            this.displayName = displayName == null ? this.registryId : displayName;
            this.isController = isController;
            this.isOptionalHatch = isOptionalHatch;
        }
    }

    /** 局部坐标系下不可变的已提取多方块蓝图（默认控制器朝北 NORTH = -Z）。 */
    public static final class MultiblockBlueprint {
        public final String id;
        public final String displayName;
        public final List<BlockSpec> blocks;
        public final int minY;
        public final int maxY;
        public final int sizeX;
        public final int sizeY;
        public final int sizeZ;

        public MultiblockBlueprint(String id, String displayName, List<BlockSpec> blocks) {
            this.id = id == null ? "" : id;
            this.displayName = displayName == null ? this.id : displayName;
            this.blocks = blocks == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(blocks));
            int minX = 0, maxX = 0, loY = 0, hiY = 0, minZ = 0, maxZ = 0;
            if (!this.blocks.isEmpty()) {
                minX = maxX = this.blocks.get(0).dx;
                loY = hiY = this.blocks.get(0).dy;
                minZ = maxZ = this.blocks.get(0).dz;
                for (BlockSpec b : this.blocks) {
                    if (b.dx < minX) minX = b.dx;
                    if (b.dx > maxX) maxX = b.dx;
                    if (b.dy < loY) loY = b.dy;
                    if (b.dy > hiY) hiY = b.dy;
                    if (b.dz < minZ) minZ = b.dz;
                    if (b.dz > maxZ) maxZ = b.dz;
                }
            }
            this.minY = loY;
            this.maxY = hiY;
            this.sizeX = maxX - minX + 1;
            this.sizeY = hiY - loY + 1;
            this.sizeZ = maxZ - minZ + 1;
        }

        public int recommendedLiftY() {
            return Math.max(0, -minY);
        }
    }

    /**
     * 纯 Java 旋转数学工具（零 Minecraft 导入），方便单元测试在无头环境下验证绕 Y 轴 90 度旋转与朝向映射。
     */
    public static final class PureMath {
        private PureMath() {}

        /** 从俯视角度将局部偏移 `(dx, dy, dz)` 绕 +Y 轴顺时针旋转 `rotSteps`（0..3）个 90 度。 */
        public static int[] rotateOffset(int dx, int dy, int dz, int rotSteps) {
            int r = ((rotSteps % 4) + 4) % 4;
            switch (r) {
                case 1: return new int[]{-dz, dy, dx};
                case 2: return new int[]{-dx, dy, -dz};
                case 3: return new int[]{dz, dy, -dx};
                default: return new int[]{dx, dy, dz};
            }
        }

        /** 将水平 ForgeDirection 序号（`2=北, 5=东, 3=南, 4=西`）顺时针旋转 `rotSteps` 个 90 度。 */
        public static int rotateFacing(int forgeDirOrdinal, int rotSteps) {
            int[] ring = {2, 5, 3, 4}; // 北(NORTH)、东(EAST)、南(SOUTH)、西(WEST)
            int idx = -1;
            for (int i = 0; i < ring.length; i++) {
                if (ring[i] == forgeDirOrdinal) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) return forgeDirOrdinal;
            int nextIdx = ((idx + rotSteps) % 4 + 4) % 4;
            return ring[nextIdx];
        }
    }

    /** 纯 Java 内置多方块结构模板（零 Minecraft 导入）。 */
    public static final class BuiltInTemplates {
        private BuiltInTemplates() {}

        /** 对齐 GT 的 main 结构与控制器偏移。整层仓室提示可能没有任何实体外壳可供推断。 */
        static MultiblockBlueprint gtShell(ItemKey controller, ItemKey casing, ItemKey coil, ItemKey muffler) {
            if (controller == null || casing == null || (coil == null) != (muffler == null)) return null;
            boolean blast = coil != null;
            List<BlockSpec> specs = new ArrayList<>();
            int bottom = blast ? 0 : -1;
            int top = blast ? 3 : 1;
            for (int y = bottom; y <= top; y++) {
                for (int x = -1; x <= 1; x++) for (int z = 0; z <= 2; z++) {
                    boolean center = x == 0 && z == 1;
                    boolean middle = y > bottom && y < top;
                    if (middle && center) continue;
                    boolean main = x == 0 && y == 0 && z == 0;
                    boolean exhaust = blast && center && y == top;
                    boolean heating = blast && middle;
                    ItemKey part = main ? controller : exhaust ? muffler : heating ? coil : casing;
                    specs.add(new BlockSpec(x, y, z, part.registryId, part.meta, part.displayName,
                            main, !main && !exhaust && !heating, exhaust));
                }
            }
            return new MultiblockBlueprint("gt5u:" + controller.canonicalKey(), controller.displayName, specs);
        }

        public static MultiblockBlueprint forRegistryAndMeta(String registryId, int meta) {
            if ("Railcraft:machine.alpha".equals(registryId)) {
                if (meta == 7) {
                    return buildHollowBox(
                            "railcraft:coke_oven",
                            RtsI18n.zhEn("焦炉 (Coke Oven 3x3x3)", "Coke Oven (3x3x3)"),
                            "Railcraft:machine.alpha", 7,
                            RtsI18n.zhEn("焦炉砖", "Coke Oven Brick"),
                            1, 3, 1);
                }
                if (meta == 12) {
                    return buildHollowBox(
                            "railcraft:blast_furnace",
                            RtsI18n.zhEn("铁路高炉 (Blast Furnace 3x4x3)", "Railcraft Blast Furnace (3x4x3)"),
                            "Railcraft:machine.alpha", 12,
                            RtsI18n.zhEn("高炉砖", "Blast Furnace Brick"),
                            1, 4, 1);
                }
                if (meta == 14) {
                    return buildHollowBox(
                            "railcraft:water_tank",
                            RtsI18n.zhEn("铁路水塔 (Water Tank 3x3x3)", "Railcraft Water Tank (3x3x3)"),
                            "Railcraft:machine.alpha", 14,
                            RtsI18n.zhEn("水塔墙板", "Water Tank Siding"),
                            1, 3, 1);
                }
            }
            return null;
        }

        private static MultiblockBlueprint buildHollowBox(String id, String name, String reg, int meta,
                                                          String blockName, int halfX, int heightY, int halfZ) {
            List<BlockSpec> list = new ArrayList<>();
            for (int dy = 0; dy < heightY; dy++) {
                for (int dx = -halfX; dx <= halfX; dx++) {
                    for (int dz = -halfZ; dz <= halfZ; dz++) {
                        boolean interior = Math.abs(dx) < halfX && Math.abs(dz) < halfZ && dy > 0 && dy < heightY - 1;
                        if (interior) continue;
                        boolean isCtrl = (dx == 0 && dy == 1 && dz == -halfZ);
                        list.add(new BlockSpec(dx, dy, dz, reg, meta, blockName, isCtrl, false));
                    }
                }
            }
            return new MultiblockBlueprint(id, name, list);
        }
    }

    private static final Map<String, Optional<MultiblockBlueprint>> CACHE = new ConcurrentHashMap<>();
    private static volatile String cachedLanguageCode = "";

    public static void clearCache() {
        CACHE.clear();
        cachedLanguageCode = "";
    }

    public static boolean isConstructable(ItemStack stack) {
        try {
            if (stack == null || !(stack.getItem() instanceof gregtech.common.blocks.ItemMachines)) return false;
            Object mte = gregtech.common.blocks.ItemMachines.getMetaTileEntity(stack);
            return mte instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructable
                    || mte instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider;
        } catch (LinkageError | RuntimeException ignored) {
            return false;
        }
    }

    /** S3：同时支持 {@code IConstructable} 与 {@code IConstructableProvider.getConstructable()}。 */
    private static com.gtnewhorizon.structurelib.alignment.constructable.IConstructable asConstructable(Object mte) {
        if (mte instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructable) {
            return (com.gtnewhorizon.structurelib.alignment.constructable.IConstructable) mte;
        }
        if (mte instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider) {
            try {
                return ((com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider) mte)
                        .getConstructable();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    public static MultiblockBlueprint extract(ItemStack stack, World world) {
        if (stack == null || stack.getItem() == null) return null;
        String lang = RtsI18n.activeLanguageCode();
        if (!lang.equals(cachedLanguageCode)) {
            CACHE.clear();
            cachedLanguageCode = lang;
        }
        ItemKey key = ItemKeyAdapter.fromStack(stack);
        if (key == null) return null;
        String ck = key.canonicalKey();
        Optional<MultiblockBlueprint> cached = CACHE.get(ck);
        if (cached != null) {
            return cached.orElse(null);
        }

        MultiblockBlueprint builtIn = BuiltInTemplates.forRegistryAndMeta(key.registryId, key.meta);
        if (builtIn != null) {
            CACHE.put(ck, Optional.of(builtIn));
            return builtIn;
        }

        if (world == null) {
            return null;
        }

        MultiblockBlueprint captured = null;
        try {
            captured = StructureLibCapture.tryCapture(stack, key, world);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[MultiblockExtract] Failed for {}: {}", ck, t.toString());
            return null;
        }
        CACHE.put(ck, Optional.ofNullable(captured));
        return captured;
    }

    /** 将运行时 StructureLib + GT5u 反射逻辑隔离在静态内部类中，确保单元测试永远不会触发加载 MC 类。 */
    private static final class StructureLibCapture {
        private static final int ORIGIN_Y = 64;

        private static final class CapturedCell {
            final int dx, dy, dz;
            final Block block;
            final int meta;

            CapturedCell(int dx, int dy, int dz, Block block, int meta) {
                this.dx = dx;
                this.dy = dy;
                this.dz = dz;
                this.block = block;
                this.meta = meta;
            }
        }

        static MultiblockBlueprint tryCapture(ItemStack stack, ItemKey controllerKey, World world) throws Exception {
            if (!(stack.getItem() instanceof gregtech.common.blocks.ItemMachines)) return null;
            gregtech.api.interfaces.metatileentity.IMetaTileEntity template = null;
            try {
                template = gregtech.common.blocks.ItemMachines.getMetaTileEntity(stack);
            } catch (LinkageError | RuntimeException ignored) {}
            com.gtnewhorizon.structurelib.alignment.constructable.IConstructable templateConstructable =
                    asConstructable(template);
            if (templateConstructable == null) return null;
            // 仅为 GT 原版这两个精确类型使用固定布局，分支或自定义子类仍按其自己的 construct 提取。
            String type = template.getClass().getName();
            if ("gregtech.common.tileentities.machines.multi.MTEElectricBlastFurnace".equals(type)) {
                var coil = ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Casing_Coil_Cupronickel.get(1L));
                var muffler = ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Hatch_Muffler_LV.get(1L));
                if (coil == null || muffler == null) return null;
                return BuiltInTemplates.gtShell(controllerKey,
                        ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Casing_HeatProof.get(1L)), coil, muffler);
            }
            if ("gregtech.common.tileentities.machines.multi.MTEVacuumFreezer".equals(type)) {
                return BuiltInTemplates.gtShell(controllerKey,
                        ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Casing_FrostProof.get(1L)), null, null);
            }
            gregtech.api.metatileentity.BaseMetaTileEntity dummy = new gregtech.api.metatileentity.BaseMetaTileEntity();
            dummy.setWorldObj(world);
            dummy.xCoord = 0;
            dummy.yCoord = ORIGIN_Y;
            dummy.zCoord = 0;
            gregtech.api.interfaces.metatileentity.IMetaTileEntity fresh = template.newMetaEntity(dummy);
            // GT 的 newMetaEntity 通常只创建机型实例。buildPiece 通过反向引用取得基座和世界。
            if (fresh == template) return null;
            fresh.setBaseMetaTileEntity(dummy);
            if (fresh.getBaseMetaTileEntity() != dummy || dummy.getMetaTileEntity() != fresh) return null;
            dummy.setFrontFacing(ForgeDirection.NORTH);
            com.gtnewhorizon.structurelib.alignment.constructable.IConstructable constructable =
                    asConstructable(fresh);
            if (constructable == null) {
                // provider 的新实例必须自己给出 constructable；非 provider 的走模板（原行为）。
                if (fresh instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructableProvider) {
                    return null;
                }
                constructable = templateConstructable;
            }

            List<CapturedCell> raw = new ArrayList<>();
            Field proxyField = com.gtnewhorizon.structurelib.StructureLib.class.getDeclaredField("proxy");
            proxyField.setAccessible(true);
            Object prevProxy = proxyField.get(null);
            com.gtnewhorizon.structurelib.CommonProxy capProxy = new com.gtnewhorizon.structurelib.CommonProxy() {
                @Override
                public void hintParticleTinted(World w, int x, int y, int z, IIcon[] icons, short[] rgb) {
                    recordCell(raw, x, y - ORIGIN_Y, z, null, -1);
                }

                @Override
                public void hintParticleTinted(World w, int x, int y, int z, Block b, int meta, short[] rgb) {
                    recordCell(raw, x, y - ORIGIN_Y, z, b, meta);
                }

                @Override
                public void hintParticle(World w, int x, int y, int z, IIcon[] icons) {
                    recordCell(raw, x, y - ORIGIN_Y, z, null, -1);
                }

                @Override
                public void hintParticle(World w, int x, int y, int z, Block b, int meta) {
                    recordCell(raw, x, y - ORIGIN_Y, z, b, meta);
                }
            };
            Item triggerItem = com.gtnewhorizon.structurelib.StructureLibAPI.getDefaultHologramItem();
            ItemStack trigger = triggerItem != null ? new ItemStack(triggerItem, 1, 0) : null;
            try {
                proxyField.set(null, capProxy);
                constructable.construct(trigger, true);
            } finally {
                proxyField.set(null, prevProxy);
            }
            if (raw.isEmpty()) {
                return null;
            }

            Block hintBlock = com.gtnewhorizon.structurelib.StructureLibAPI.getBlockHint();
            // 对坐标去重，并统计出现最多的实体外壳方块作为通用仓室槽位的默认填充方块
            Map<Long, CapturedCell> byCoord = new LinkedHashMap<>();
            Map<String, Integer> casingFreq = new HashMap<>();
            Map<String, ItemKey> casingKeyMap = new HashMap<>();
            for (CapturedCell c : raw) {
                if (c.block == Blocks.air || (c.block == hintBlock && c.meta == 13)) continue;
                if (c.block == hintBlock && c.meta > 13) return null;
                long pk = (((long) (c.dx + 1024)) << 40) | (((long) (c.dy + 1024)) << 20) | (long) (c.dz + 1024);
                if (c.block == null && byCoord.containsKey(pk)) continue;
                byCoord.put(pk, c);
                if (c.block != null && c.block != hintBlock) {
                    ItemKey ik = ItemKeyAdapter.fromStack(new ItemStack(c.block, 1, c.meta));
                    if (ik != null) {
                        String ck = ik.canonicalKey();
                        casingFreq.merge(ck, 1, Integer::sum);
                        casingKeyMap.putIfAbsent(ck, ik);
                    }
                }
            }

            ItemKey fallbackCasing = null;
            int bestCnt = -1;
            for (Map.Entry<String, Integer> e : casingFreq.entrySet()) {
                if (e.getValue() > bestCnt) {
                    bestCnt = e.getValue();
                    fallbackCasing = casingKeyMap.get(e.getKey());
                }
            }

            List<BlockSpec> specs = new ArrayList<>(byCoord.size() + 1);
            // 控制器本体固定位于局部原点 (0, 0, 0)
            specs.add(new BlockSpec(0, 0, 0,
                    controllerKey.registryId, controllerKey.meta, controllerKey.displayName, true, false));
            for (CapturedCell c : byCoord.values()) {
                if (c.dx == 0 && c.dy == 0 && c.dz == 0) continue;
                if (c.block == null) return null;
                if (c.block == hintBlock) {
                    if (fallbackCasing == null) return null;
                    specs.add(new BlockSpec(c.dx, c.dy, c.dz,
                            fallbackCasing.registryId, fallbackCasing.meta,
                            fallbackCasing.displayName, false, true));
                } else {
                    ItemKey ik = ItemKeyAdapter.fromStack(new ItemStack(c.block, 1, c.meta));
                    if (ik == null) {
                        String reg = String.valueOf(GameData.getBlockRegistry().getNameForObject(c.block));
                        ik = ItemKey.of(reg, c.meta, c.block.getLocalizedName());
                    }
                    specs.add(new BlockSpec(c.dx, c.dy, c.dz,
                            ik.registryId, ik.meta, ik.displayName, false, false));
                }
            }
            if (specs.size() <= 1) {
                return null;
            }
            return new MultiblockBlueprint(
                    "gt5u:" + controllerKey.canonicalKey(),
                    controllerKey.displayName,
                    specs);
        }

        private static void recordCell(List<CapturedCell> out, int dx, int dy, int dz, Block b, int meta) {
            if (b == Blocks.air) return;
            if (Math.abs(dx) > 32 || Math.abs(dy) > 32 || Math.abs(dz) > 32)
                throw new IllegalArgumentException("Structure exceeds preview bounds");
            out.add(new CapturedCell(dx, dy, dz, b, meta));
        }
    }
}
