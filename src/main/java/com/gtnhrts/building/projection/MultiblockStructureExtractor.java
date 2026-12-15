package com.gtnhrts.building.projection;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.world.BlockPos3;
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

        public BlockSpec(int dx, int dy, int dz, String registryId, int meta, String displayName,
                         boolean isController, boolean isOptionalHatch) {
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
            gregtech.api.interfaces.metatileentity.IMetaTileEntity template = null;
            try {
                template = gregtech.common.blocks.ItemMachines.getMetaTileEntity(stack);
            } catch (LinkageError | RuntimeException ignored) {}
            if (!(template instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructable)) {
                return null;
            }
            gregtech.api.metatileentity.BaseMetaTileEntity dummy = new gregtech.api.metatileentity.BaseMetaTileEntity();
            dummy.setWorldObj(world);
            dummy.xCoord = 0;
            dummy.yCoord = ORIGIN_Y;
            dummy.zCoord = 0;
            gregtech.api.interfaces.metatileentity.IMetaTileEntity fresh = template.newMetaEntity(dummy);
            if (!(fresh instanceof com.gtnewhorizon.structurelib.alignment.constructable.IConstructable)) {
                return null;
            }
            dummy.setMetaTileEntity(fresh);
            dummy.setFrontFacing(ForgeDirection.NORTH);

            List<CapturedCell> raw = new ArrayList<>();
            Field proxyField = com.gtnewhorizon.structurelib.StructureLib.class.getDeclaredField("proxy");
            proxyField.setAccessible(true);
            Object prevProxy = proxyField.get(null);
            com.gtnewhorizon.structurelib.CommonProxy capProxy = new com.gtnewhorizon.structurelib.CommonProxy() {
                @Override
                public void hintParticleTinted(World w, int x, int y, int z, IIcon[] icons, short[] rgb) {
                    // 仅含贴图提示的占位符缺少实际方块/Meta 信息，直接忽略
                }

                @Override
                public void hintParticleTinted(World w, int x, int y, int z, Block b, int meta, short[] rgb) {
                    recordCell(raw, x, y - ORIGIN_Y, z, b, meta);
                }

                @Override
                public void hintParticle(World w, int x, int y, int z, IIcon[] icons) {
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
                ((com.gtnewhorizon.structurelib.alignment.constructable.IConstructable) fresh).construct(trigger, true);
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
                if (c.block == null || c.block == Blocks.air) continue;
                if (c.block == hintBlock && c.meta >= 13) continue; // AIR(13) 空气、NOT_AIR(14) 非空气、ERROR(15) 错误标记
                long pk = (((long) (c.dx + 1024)) << 40) | (((long) (c.dy + 1024)) << 20) | (long) (c.dz + 1024);
                byCoord.put(pk, c);
                if (c.block != hintBlock) {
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
                if (c.block == hintBlock) {
                    if (fallbackCasing == null) continue;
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
            if (b == null || b == Blocks.air) return;
            if (Math.abs(dx) > 32 || Math.abs(dy) > 32 || Math.abs(dz) > 32) return;
            out.add(new CapturedCell(dx, dy, dz, b, meta));
        }
    }
}
