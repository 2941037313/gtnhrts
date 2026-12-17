package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.GtnhOreSimulator.DimensionVeinPool;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.DungeonObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityMobSpawner;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 面向 GTNH 2.9.x (1.7.10) SeedCracker 的被动式限流纯客户端世界特征扫描器。
 *
 * <p>无需依赖原版神殿，每客户端 tick 最多扫描周围 2 个已加载区块，自动识别采集：
 * <ul>
 *   <li><b>GTNH 现代村庄</b>（{@code VillageNames MapGenVillageVN} 50ch 网格：通过城镇中心命名木牌 + 旗帜 / 彩釉陶瓦 / 水井 {@code O(1)} 识别精确起始区块）</li>
 *   <li><b>LootGames 地下解谜地牢</b>（{@code LootGamesWorldGen}：通过 {@code PuzzleMasterBlock} TileEntity 在 {@code local(8,8)} 处 {@code O(1)} 精确识别）</li>
 *   <li><b>AE2 陨石</b>（{@code MeteoriteWorldGen}：通过原始天石包围的核心天石箱 {@code TileSkyChest} {@code O(1)} 采集方块级坐标，单颗提供 18.3 bits 熵！）</li>
 *   <li><b>VillageNames 雪屋 &amp; 海底神殿</b>、<b>Witchery 柳条人</b>（20ch 高频网格）以及兼容原版神殿</li>
 *   <li><b>GTNH 大型矿脉</b>（矿脉中心区块处的真实矿种组合与高度带）及生物群系采样点</li>
 * </ul>
 */
public final class WorldFeatureScanner {
    private static final int MAX_CHUNKS_PER_TICK = 2;
    private static final int MAX_BIOME_SAMPLES = 32;

    /** 懒加载缓存的客户端模组结构网格参数（VillageNames / Witchery / LootGames / AE2），避免重复反射。 */
    private static volatile int[] cachedVnVillageGrid;
    private static volatile int[] cachedWitcheryGrid;
    private static volatile int[] cachedLootGamesGrid;
    private static volatile Integer cachedAe2Distance;

    private final Set<Long> scannedChunks = new HashSet<>();
    private final Set<StructureObs> structures = new LinkedHashSet<>();
    /** 记录高置信度（同时具备城镇木牌+城镇旗帜）的村庄区块键值，用于淘汰毗邻次级道路木牌。 */
    private final Set<Long> highConfidenceVillages = new HashSet<>();
    private record VeinCell(int dimension, int x, int z) {}
    private final Map<VeinCell, GtnhVeinObs> gtnhVeins = new LinkedHashMap<>();
    private long veinRevision;
    private GtnhVeinObs lastChange;
    private final Set<BiomeObs> biomes = new LinkedHashSet<>();
    private final TerrainSurvey terrain = new TerrainSurvey();
    private final Set<DungeonObs> dungeons = new LinkedHashSet<>();

    private int lastDimId = Integer.MIN_VALUE;
    private int scanCursor = 0;

    public synchronized void clear() {
        scannedChunks.clear();
        structures.clear();
        highConfidenceVillages.clear();
        gtnhVeins.clear();
        lastChange = null;
        veinRevision++;
        biomes.clear();
        terrain.clear();
        dungeons.clear();
        scanCursor = 0;
        lastDimId = Integer.MIN_VALUE;
    }

    /** 根据当前客户端加载的整合包配置构造具有精确实时网格参数的结构观测。 */
    public static StructureObs createConfiguredStructureObs(StructureType type, int chunkX, int chunkZ) {
        if (type == StructureType.GTNH_VILLAGE) {
            int[] vg = resolveGtnhVillageGrid();
            if (vg[0] == 1) {
                return new StructureObs(StructureType.GTNH_VILLAGE, chunkX, chunkZ, vg[1], vg[2]);
            }
            return new StructureObs(StructureType.GTNH_VILLAGE, chunkX, chunkZ);
        }
        if (type == StructureType.WITCHERY_WICKER_MAN) {
            int[] wg = resolveWitcheryGrid();
            return new StructureObs(StructureType.WITCHERY_WICKER_MAN, chunkX, chunkZ, wg[0], wg[1]);
        }
        if (type == StructureType.LOOTGAMES_DUNGEON) {
            int[] lg = resolveLootGamesGrid();
            return new StructureObs(StructureType.LOOTGAMES_DUNGEON, chunkX, chunkZ, lg[0], lg[1]);
        }
        if (type == StructureType.AE2_METEORITE) {
            int grid = resolveAe2MeteoriteDistance();
            int margin = Math.max(1, grid / 10);
            return new StructureObs(StructureType.AE2_METEORITE, chunkX, chunkZ, grid, Math.max(1, grid - 2 * margin));
        }
        return new StructureObs(type, chunkX, chunkZ);
    }

    public synchronized void addManualStructure(StructureObs obs) {
        if (obs != null && obs.isValidRegionOffset()) {
            structures.add(obs);
            // 手动录入的村庄观测视为高置信度锚点，防止被邻近自动扫描到的低置信度水井覆盖
            if (obs.type == StructureType.GTNH_VILLAGE || obs.type == StructureType.VILLAGE) {
                highConfidenceVillages.add(GtnhOreSimMath.packChunkPos(obs.chunkX, obs.chunkZ));
            }
        }
    }

    public synchronized boolean removeStructure(StructureObs obs) {
        if (obs == null) return false;
        // 删除结构观测时同步移除对应的高置信度村庄区块标记
        highConfidenceVillages.remove(GtnhOreSimMath.packChunkPos(obs.chunkX, obs.chunkZ));
        return structures.remove(obs);
    }

    public synchronized boolean removeGtnhVein(GtnhVeinObs obs) {
        if (obs == null || gtnhVeins.remove(new VeinCell(obs.dimId, obs.oreseedX, obs.oreseedZ)) == null) return false;
        lastChange = obs;
        veinRevision++;
        return true;
    }

    public synchronized long getVeinRevision() {
        return veinRevision;
    }

    /** 适合增量更新的单个变动。清空或连续多次变动时让调用方完整刷新。 */
    public synchronized GtnhVeinObs singleChangeSince(long revision) {
        return revision + 1 == veinRevision ? lastChange : null;
    }

    public synchronized GtnhVeinObs getVein(int dimension, int x, int z) {
        return gtnhVeins.get(new VeinCell(dimension, x, z));
    }

    public synchronized boolean removeBiome(BiomeObs obs) {
        return obs != null && biomes.remove(obs);
    }

    public synchronized List<StructureObs> getStructures() {
        return new ArrayList<>(structures);
    }

    public synchronized List<GtnhVeinObs> getGtnhVeins() {
        return new ArrayList<>(gtnhVeins.values());
    }

    public synchronized TerrainProfile getTerrain() {
        return terrain.snapshot();
    }

    /** 手动扫描和被动扫描共享维度边界，跨维度不复用同坐标的已扫描标记。 */
    public synchronized void identifyWorld(World world) {
        if (world == null || world.provider == null) return;
        int dim = world.provider.dimensionId;
        if (dim != lastDimId) {
            scannedChunks.clear();
            lastDimId = dim;
            scanCursor = 0;
        }
        terrain.identify(world);
    }

    public synchronized List<BiomeObs> getBiomes() {
        return new ArrayList<>(biomes);
    }

    public synchronized List<DungeonObs> getDungeons() {
        return new ArrayList<>(dungeons);
    }

    public synchronized int getScannedChunkCount() {
        return scannedChunks.size();
    }

    public synchronized double getEstimatedBits() {
        // 按每条已采集结构观测的实际类型熵值（如 AE2 精确陨石 18.3b、村庄 8.6b）与 GTNH 矿脉样本精确汇总总信息熵
        return GtnhSeedCrackerMath.estimateConstraintBits(new ArrayList<>(structures), new ArrayList<>(gtnhVeins.values()));
    }

    /** 当 SeedCracker 扫描激活时，每客户端 tick 调用一次。 */
    public void tickScan(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;
        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        if (dimId != lastDimId) identifyWorld(world);

        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        int radius = 5;
        int side = radius * 2 + 1;
        int total = side * side;

        int scannedThisTick = 0;
        for (int tries = 0; tries < total && scannedThisTick < MAX_CHUNKS_PER_TICK; tries++) {
            int idx = scanCursor;
            scanCursor = (scanCursor + 1) % total;
            int cx = pcx + (idx % side) - radius;
            int cz = pcz + (idx / side) - radius;
            long key = GtnhOreSimMath.packChunkPos(cx, cz);
            boolean alreadyScanned;
            synchronized (this) {
                alreadyScanned = scannedChunks.contains(key);
            }
            if (alreadyScanned) continue;
            if (!world.getChunkProvider().chunkExists(cx, cz)) continue;

            Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
            if (chunk == null || !chunk.isChunkLoaded || chunk.isEmpty()) continue;
            scannedThisTick++;
            scanSingleChunk(world, dimId, chunk, cx, cz);
        }
    }

    /** 立即扫描 {@code radius} 区块半径内的所有已加载区块（供端到端测试或 UI 手动「扫描」按钮使用）。 */
    public int scanLoadedChunksNow(World world, int centerCx, int centerCz, int radius) {
        if (world == null || world.provider == null || world.getChunkProvider() == null) return 0;
        identifyWorld(world);
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        int count = 0;
        for (int cx = centerCx - radius; cx <= centerCx + radius; cx++) {
            for (int cz = centerCz - radius; cz <= centerCz + radius; cz++) {
                if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                if (chunk == null || !chunk.isChunkLoaded || chunk.isEmpty()) continue;
                if (scanSingleChunk(world, dimId, chunk, cx, cz)) count++;
            }
        }
        return count;
    }

    private boolean scanSingleChunk(World world, int dimId, Chunk chunk, int cx, int cz) {
        BiomeGenBase center = null;
        synchronized (this) {
            if (dimId == 0) {
                // 群系样本达到上限后仍要继续核对地形。尚未收到群系的区块留待下次扫描。
                center = terrain.observe(chunk);
                if (center == null) return false;
                if (biomes.size() < MAX_BIOME_SAMPLES && (cx & 1) == 0 && (cz & 1) == 0) {
                    biomes.add(new BiomeObs(cx * 16 + 8, cz * 16 + 8, center.biomeID));
                }
            }
            scannedChunks.add(GtnhOreSimMath.packChunkPos(cx, cz));
        }

        // 2. O(tiles) 零开销 TileEntity 扫描：同时识别 GTNH 现代村庄、LootGames 地下地牢、AE2 陨石天石箱与刷怪笼地牢！
        boolean foundVillageFromTiles = inspectChunkTileEntities(world, dimId, chunk, cx, cz);

        // 3. 若当前区块是矿脉中心区块，则尝试识别其中的 GTNH 大型矿脉！
        try {
            OregenMode mode = GtnhOreSimulator.getActiveOregenMode();
            if (GtnhOreSimMath.isOreChunk(cx, cz, mode)) {
                detectGtnhVeinInOreChunk(world, dimId, cx, cz);
            }
        } catch (LinkageError ignored) {
            // 轻量级开发客户端环境下可能未安装可选依赖 GregTech5u
        }

        // 4. 检测主世界方块级特征结构（雪屋、海底神殿、Witchery 柳条人、无木牌水井村庄及原版神殿）
        if (dimId == 0) {
            detectOverworldStructure(world, cx, cz, foundVillageFromTiles, center);
        }
        return true;
    }

    /**
     * 扫描单个已加载区块的 {@code chunkTileEntityMap}（复杂度 {@code O(tiles)}，无需遍历 65,536 个方块）：
     * 一次性提取刷怪笼地牢、{@code VillageNames} 城镇中心木牌/旗帜、{@code LootGames} 地下解谜主控方块与 {@code AE2} 陨石天石箱。
     *
     * @return 若通过城镇中心木牌或旗帜确认当前区块为村庄起始区块则返回 {@code true}
     */
    private boolean inspectChunkTileEntities(World world, int dimId, Chunk chunk, int cx, int cz) {
        boolean detectedVillage = false;
        try {
            @SuppressWarnings("unchecked")
            Map<?, TileEntity> teMap = chunk.chunkTileEntityMap;
            if (teMap == null || teMap.isEmpty()) return false;

            List<TileEntitySign> townSigns = null;
            List<TileEntity> banners = null;

            for (TileEntity te : teMap.values()) {
                if (te == null) continue;
                if (te instanceof TileEntityMobSpawner) {
                    inspectDungeonFloor(world, te.xCoord, te.yCoord, te.zCoord);
                    continue;
                }
                if (dimId != 0) continue;

                if (te instanceof TileEntitySign) {
                    TileEntitySign sign = (TileEntitySign) te;
                    if ((sign.xCoord >> 4) == cx && (sign.zCoord >> 4) == cz
                            && isVillageNamesTownSignText(sign.signText)) {
                        if (townSigns == null) townSigns = new ArrayList<>(2);
                        townSigns.add(sign);
                    }
                    continue;
                }

                String teCls = te.getClass().getName();
                String teClsLower = teCls.toLowerCase(Locale.ROOT);

                // VillageNames / Et Futurum / Gany's Surface 城镇中心旗帜
                if (teClsLower.contains("banner")) {
                    if (banners == null) banners = new ArrayList<>(2);
                    banners.add(te);
                    continue;
                }

                // GTNH LootGames 地下解谜地牢：PuzzleMasterBlock 严格生成在 (chunkX*16 + 8, y, chunkZ*16 + 8)
                if ((te.xCoord & 15) == 8 && (te.zCoord & 15) == 8
                        && (teClsLower.contains("lootgames") || teClsLower.contains("puzzlemaster"))) {
                    if (verifyNaturalLootGamesDungeon(world, te.xCoord, te.yCoord, te.zCoord)) {
                        int[] lg = resolveLootGamesGrid();
                        StructureObs obs = new StructureObs(StructureType.LOOTGAMES_DUNGEON, cx, cz, lg[0], lg[1]);
                        if (obs.isValidRegionOffset()) {
                            synchronized (this) {
                                structures.add(obs);
                            }
                        }
                    }
                    continue;
                }

                // GTNH AE2 陨石核心天石箱：appeng.tile.storage.TileSkyChest（须被原始陨石天石包围以排除玩家搬回家的箱子）
                if (teCls.equals("appeng.tile.storage.TileSkyChest") || teClsLower.endsWith("tileskychest")) {
                    if (verifyNaturalAe2MeteoriteChest(world, te.xCoord, te.yCoord, te.zCoord)) {
                        StructureObs obs = StructureObs.ae2MeteoriteBlock(
                                te.xCoord, te.zCoord, resolveAe2MeteoriteDistance());
                        if (obs.isValidRegionOffset()) {
                            synchronized (this) {
                                structures.add(obs);
                            }
                        }
                    }
                }
            }

            if (dimId == 0) {
                if (townSigns != null && !townSigns.isEmpty()) {
                    boolean hasBanner = (banners != null && !banners.isEmpty());
                    if (!hasBanner) {
                        for (TileEntitySign s : townSigns) {
                            if (hasBannerBlockNear(world, s.xCoord, s.yCoord, s.zCoord, 14)) {
                                hasBanner = true;
                                break;
                            }
                        }
                    }
                    if (recordVillageCandidate(cx, cz, hasBanner)) {
                        detectedVillage = true;
                    }
                } else if (banners != null && !banners.isEmpty()) {
                    // 若城镇木牌被破坏但城镇旗帜仍在：校验旗帜在区块内偏移 >= 2 且周围存在 VillageNames 彩块/彩陶城镇中心地基
                    for (TileEntity b : banners) {
                        if ((b.xCoord >> 4) == cx && (b.zCoord >> 4) == cz
                                && (b.xCoord & 15) >= 2 && (b.zCoord & 15) >= 2
                                && hasTownCenterDecorNear(world, b.xCoord, b.yCoord, b.zCoord)) {
                            if (recordVillageCandidate(cx, cz, false)) {
                                detectedVillage = true;
                            }
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return detectedVillage;
    }

    /** 委托 {@link SeedObservations#isVillageNamesTownSignText(String[])} 判定木牌文本是否为 GTNH 城镇中心欢迎牌。 */
    public static boolean isVillageNamesTownSignText(String[] signText) {
        return SeedObservations.isVillageNamesTownSignText(signText);
    }

    /** 在城镇木牌周围指定半径内搜索是否存在旗帜方块（部分模组旗帜可能不带常规 Banner 类名 TileEntity）。 */
    private boolean hasBannerBlockNear(World world, int x, int y, int z, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int tx = x + dx;
                int tz = z + dz;
                if (!world.getChunkProvider().chunkExists(tx >> 4, tz >> 4)) continue;
                for (int dy = -3; dy <= 5; dy++) {
                    Block b = world.getBlock(tx, y + dy, tz);
                    if (b == null || b == Blocks.air) continue;
                    String reg = safeBlockName(b);
                    if (reg.endsWith(":banner") || reg.contains("banner")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** 校验旗帜周围是否存在 {@code VillageNames} 城镇中心标志性的染色粘土/混凝土/彩釉陶瓦与石砖道路地基。 */
    private boolean hasTownCenterDecorNear(World world, int bx, int by, int bz) {
        int coloredBlocks = 0;
        int masonryOrPath = 0;
        for (int dx = -6; dx <= 6; dx += 2) {
            for (int dz = -6; dz <= 6; dz += 2) {
                int tx = bx + dx;
                int tz = bz + dz;
                if (!world.getChunkProvider().chunkExists(tx >> 4, tz >> 4)) continue;
                for (int dy = -3; dy <= 2; dy++) {
                    Block b = world.getBlock(tx, by + dy, tz);
                    if (b == null || b == Blocks.air) continue;
                    if (b == Blocks.stained_hardened_clay) {
                        coloredBlocks++;
                    } else if (b == Blocks.cobblestone || b == Blocks.mossy_cobblestone
                            || b == Blocks.stonebrick || b == Blocks.sandstone || b == Blocks.planks
                            || b == Blocks.gravel) {
                        masonryOrPath++;
                    } else {
                        String reg = safeBlockName(b);
                        if (reg.contains("concrete") || reg.contains("glazed") || reg.contains("terracotta")) {
                            coloredBlocks += 2;
                        } else if (reg.contains("grass_path") || reg.contains("path")) {
                            masonryOrPath++;
                        }
                    }
                }
            }
        }
        return coloredBlocks >= 4 && masonryOrPath >= 6;
    }

    /**
     * 记录检测到的村庄起始区块候选。
     * 由于 GTNH 村庄最小间距为 30 区块（原版为 8 区块），8 区块半径内至多只属于同一个村庄：
     * 高置信度（城镇中心木牌 + 城镇旗帜）候选会自动覆盖半径 8 区块内的低置信度候选。
     */
    private synchronized boolean recordVillageCandidate(int cx, int cz, boolean highConfidence) {
        int[] vg = resolveGtnhVillageGrid();
        StructureObs obs = (vg[0] == 1)
                ? new StructureObs(StructureType.GTNH_VILLAGE, cx, cz, vg[1], vg[2])
                : new StructureObs(StructureType.VILLAGE, cx, cz);
        if (!obs.isValidRegionOffset()) {
            return false;
        }

        Iterator<StructureObs> it = structures.iterator();
        while (it.hasNext()) {
            StructureObs existing = it.next();
            if (existing.type != StructureType.GTNH_VILLAGE && existing.type != StructureType.VILLAGE) {
                continue;
            }
            int dcx = Math.abs(existing.chunkX - cx);
            int dcz = Math.abs(existing.chunkZ - cz);
            if (dcx <= 7 && dcz <= 7) {
                long exKey = GtnhOreSimMath.packChunkPos(existing.chunkX, existing.chunkZ);
                boolean exHigh = highConfidenceVillages.contains(exKey);
                if (existing.chunkX == cx && existing.chunkZ == cz) {
                    if (highConfidence) highConfidenceVillages.add(exKey);
                    return true;
                }
                if (highConfidence && !exHigh) {
                    it.remove();
                    highConfidenceVillages.remove(exKey);
                } else {
                    return false;
                }
            }
        }

        structures.add(obs);
        if (highConfidence) {
            highConfidenceVillages.add(GtnhOreSimMath.packChunkPos(cx, cz));
        }
        return true;
    }

    /** 校验 {@code PuzzleMasterBlock} 周围确实存在至少 4 块天然 {@code lootgames:*} 地牢结构砖块，排除玩家手放方块。 */
    private boolean verifyNaturalLootGamesDungeon(World world, int x, int y, int z) {
        if (y < 5 || y > 120) return false;
        int dungeonBlocks = 0;
        for (int dx = -2; dx <= 2; dx += 2) {
            for (int dz = -2; dz <= 2; dz += 2) {
                for (int dy = -4; dy <= 1; dy++) {
                    Block b = world.getBlock(x + dx, y + dy, z + dz);
                    if (b == null || b == Blocks.air) continue;
                    String reg = safeBlockName(b);
                    if (reg.startsWith("lootgames:")) {
                        dungeonBlocks++;
                    }
                }
            }
        }
        return dungeonBlocks >= 4;
    }

    /** 校验 {@code TileSkyChest} 为 {@code meta=0} 原始天石箱且周围 7x7x7 内包裹有 >=8 块天然原始陨石天石，彻底排除玩家搬回基地的天石箱。 */
    private boolean verifyNaturalAe2MeteoriteChest(World world, int x, int y, int z) {
        Block chestBlock = world.getBlock(x, y, z);
        if (chestBlock == null) return false;
        // 仅接受原始天石箱（meta=0），排除玩家合成的平滑天石箱（meta=1）
        if (world.getBlockMetadata(x, y, z) != 0) return false;

        int rawSkyStone = 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    Block b = world.getBlock(x + dx, y + dy, z + dz);
                    if (b == null || b == Blocks.air) continue;
                    String reg = safeBlockName(b);
                    if (reg.contains("blockskystone") && world.getBlockMetadata(x + dx, y + dy, z + dz) == 0) {
                        rawSkyStone++;
                        if (rawSkyStone >= 8) return true;
                    }
                }
            }
        }
        return false;
    }

    private void inspectDungeonFloor(World world, int sx, int sy, int sz) {
        if (sy < 3 || sy > 240) return;
        int cobble = 0;
        int mossy = 0;
        int fy = sy - 1;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                Block b = world.getBlock(sx + dx, fy, sz + dz);
                if (b == Blocks.cobblestone) cobble++;
                else if (b == Blocks.mossy_cobblestone) mossy++;
            }
        }
        if (mossy >= 6 && (cobble + mossy) >= 18) {
            synchronized (this) {
                dungeons.add(new DungeonObs(sx, sy, sz, cobble, mossy));
            }
        }
    }

    private void detectGtnhVeinInOreChunk(World world, int dimId, int oreseedX, int oreseedZ) {
        String dimName = GtnhOreSimulator.getDimensionName(world);
        DimensionVeinPool pool = GtnhOreSimulator.getDimensionPool(world, dimName);
        if (pool.veins.isEmpty()) return;

        int baseX = oreseedX * 16;
        int baseZ = oreseedZ * 16;
        Map<Integer, Integer> matCounts = new HashMap<>();
        // 按每种大型矿石材料独立跟踪其观测最低/最高 Y 值，防止邻格渗入的无关矿石污染目标矿脉的真实高度带
        Map<Integer, Integer> matMinY = new HashMap<>();
        Map<Integer, Integer> matMaxY = new HashMap<>();

        for (int x = baseX + 2; x < baseX + 16; x += 2) {
            for (int z = baseZ + 2; z < baseZ + 16; z += 2) {
                for (int y = 5; y <= 135; y++) {
                    Block b = world.getBlock(x, y, z);
                    if (b == null || b == Blocks.stone || b == Blocks.air || b == Blocks.dirt
                            || b == Blocks.gravel || b == Blocks.water || b == Blocks.netherrack
                            || b == Blocks.end_stone || b == Blocks.bedrock || b == Blocks.grass) {
                        continue;
                    }
                    try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
                        if (info != null && info.material != null && !info.isSmall) {
                            int id = info.material.getId();
                            matCounts.put(id, matCounts.getOrDefault(id, 0) + 1);
                            // 仅在该种矿石材料自身的观测集合内更新最小/最大 Y 坐标，隔绝异种渗入矿石干扰
                            Integer curMin = matMinY.get(id);
                            if (curMin == null || y < curMin) matMinY.put(id, y);
                            Integer curMax = matMaxY.get(id);
                            if (curMax == null || y > curMax) matMaxY.put(id, y);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }

        if (matCounts.isEmpty()) return;

        VeinDef bestVein = null;
        int bestScore = 0;
        int bestMatchedBlocks = 0;
        int bestMinY = 256;
        int bestMaxY = -1;
        for (VeinDef v : pool.veins) {
            int[] mats = {v.primaryId, v.secondaryId, v.betweenId, v.sporadicId};
            int uniqueDefMats = 0;
            int distinctPresent = 0;
            int matched = 0;
            int vMin = 256;
            int vMax = -1;
            for (int i = 0; i < 4; i++) {
                int mId = mats[i];
                boolean dup = false;
                for (int j = 0; j < i; j++) {
                    if (mats[j] == mId) {
                        dup = true;
                        break;
                    }
                }
                if (dup) continue;
                uniqueDefMats++;
                int cnt = matCounts.getOrDefault(mId, 0);
                if (cnt > 0) {
                    distinctPresent++;
                    matched += cnt;
                    int mn = matMinY.get(mId);
                    int mx = matMaxY.get(mId);
                    if (mn < vMin) vMin = mn;
                    if (mx > vMax) vMax = mx;
                }
            }

            // 多矿种复合矿脉要求至少命中 2 种定义矿石且总样本 >= 24 块；单矿种纯矿脉要求总样本 >= 40 块，过滤边缘渗入噪声
            int minRequiredBlocks = uniqueDefMats >= 2 ? 24 : 40;
            if (matched < minRequiredBlocks) continue;
            if (uniqueDefMats >= 2 && distinctPresent < 2) continue;
            if (vMax < v.minY - 4 || vMin > v.maxY + 8) continue;

            int pri = matCounts.getOrDefault(v.primaryId, 0);
            int sec = matCounts.getOrDefault(v.secondaryId, 0);
            int score = matched + distinctPresent * 16 + (pri > 0 && sec > 0 ? 24 : 0);
            if (score > bestScore) {
                bestScore = score;
                bestVein = v;
                bestMatchedBlocks = matched;
                bestMinY = vMin;
                bestMaxY = vMax;
            }
        }

        if (bestVein != null && bestMatchedBlocks >= 24 && bestMinY <= bestMaxY) {
            GtnhVeinObs obs = new GtnhVeinObs(dimId, dimName, oreseedX, oreseedZ,
                    bestVein.internalName, bestMinY, bestMaxY, bestMatchedBlocks);
            synchronized (this) {
                VeinCell cell = new VeinCell(dimId, oreseedX, oreseedZ);
                GtnhVeinObs previous = gtnhVeins.get(cell);
                if (previous == null || obs.matchedOreBlocks > previous.matchedOreBlocks) {
                    gtnhVeins.put(cell, obs);
                    lastChange = obs;
                    veinRevision++;
                }
            }
        }
    }

    private void detectOverworldStructure(World world, int cx, int cz, boolean alreadyDetectedVillage, BiomeGenBase biome) {
        int bx = cx * 16;
        int bz = cz * 16;
        String bName = biome.biomeName != null ? biome.biomeName.toLowerCase(Locale.ROOT) : "";

        // 1. Witchery 柳条人（20x20 区块高频网格，6x8x5 干草块雕像在 4 个朝向下均 100% 落在 (cx, cz) 的 local 0..12 内！）
        detectWitcheryWickerMan(world, cx, cz, bx, bz);

        // 2. VillageNames 雪屋（VNMapGenIgloo，在 RWG / BOP / 默认世界均启用，7x5x8 雪屋严格起点在 (cx*16, cz*16)）
        if (bName.contains("ice") || bName.contains("snow") || bName.contains("cold")
                || bName.contains("frost") || bName.contains("arctic") || bName.contains("taiga")
                || biome.getEnableSnow()) {
            detectGtnhIgloo(world, cx, cz, bx, bz);
        }

        // 3. VillageNames 海底神殿（StructureOceanMonument，中心区块 Y=48..58 含海晶石包裹的 2x2x2 金块核心）
        if (bName.contains("ocean")) {
            detectGtnhOceanMonument(world, cx, cz, bx, bz);
        }

        // 4. 村庄 6x6 起始水井兜底识别（当世界未启用新村庄木牌或木牌/旗帜均被破坏时，识别 2x2x3 封闭水井竖井）
        if (!alreadyDetectedVillage) {
            detectFallbackVillageWell(world, cx, cz, bx, bz);
        }

        // 5. 沙漠神殿（同时兼容原版橙/蓝羊毛与 GTNH VillageNames 替换为染色硬化粘土的 1.8+ 样式，要求中心竖井在当前区块）
        if (bName.contains("desert") || bName.contains("lush desert") || bName.contains("oasis")) {
            int coloredTerracottaOrWool = 0;
            int sandstone = 0;
            boolean hasTrapPlateOrCenterBlue = false;
            for (int dx = 0; dx < 16; dx += 2) {
                for (int dz = 0; dz < 16; dz += 2) {
                    for (int y = 50; y <= 82; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.stained_hardened_clay || b == Blocks.wool) {
                            int meta = world.getBlockMetadata(bx + dx, y, bz + dz);
                            if (meta == 1 || meta == 11) {
                                coloredTerracottaOrWool++;
                                if (meta == 11 && dx >= 8 && dx <= 12 && dz >= 8 && dz <= 12) {
                                    hasTrapPlateOrCenterBlue = true;
                                }
                            }
                        } else if (b == Blocks.sandstone) {
                            sandstone++;
                        } else if (b == Blocks.stone_pressure_plate) {
                            hasTrapPlateOrCenterBlue = true;
                        }
                    }
                }
            }
            if (!hasTrapPlateOrCenterBlue) {
                // 检查 (10, y, 10) 中心蓝色十字或地下压力板精确坐标
                for (int y = 50; y <= 72; y++) {
                    Block cb = world.getBlock(bx + 10, y, bz + 10);
                    if (cb == Blocks.stone_pressure_plate
                            || ((cb == Blocks.stained_hardened_clay || cb == Blocks.wool)
                            && world.getBlockMetadata(bx + 10, y, bz + 10) == 11)) {
                        hasTrapPlateOrCenterBlue = true;
                        break;
                    }
                }
            }
            if (coloredTerracottaOrWool >= 6 && sandstone >= 25 && hasTrapPlateOrCenterBlue) {
                StructureObs obs = new StructureObs(StructureType.DESERT_PYRAMID, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }

        // 6. 女巫小屋
        if (bName.contains("swamp") || bName.contains("bayou") || bName.contains("bog")) {
            boolean hasCauldron = false;
            boolean hasTable = false;
            int sprucePlanks = 0;
            for (int dx = 0; dx < 12; dx++) {
                for (int dz = 0; dz < 12; dz++) {
                    for (int y = 62; y <= 76; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.cauldron) hasCauldron = true;
                        else if (b == Blocks.crafting_table) hasTable = true;
                        else if (b == Blocks.planks && world.getBlockMetadata(bx + dx, y, bz + dz) == 1) {
                            sprucePlanks++;
                        }
                    }
                }
            }
            if (hasCauldron && hasTable && sprucePlanks >= 12) {
                StructureObs obs = new StructureObs(StructureType.WITCH_HUT, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }

        // 7. 丛林神庙
        if (bName.contains("jungle") || bName.contains("rainforest") || bName.contains("tropics")) {
            int mossy = 0;
            boolean hasDispenser = false;
            boolean hasMechanism = false;
            for (int dx = 0; dx < 15; dx += 2) {
                for (int dz = 0; dz < 15; dz += 2) {
                    for (int y = 55; y <= 95; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.mossy_cobblestone) mossy++;
                        else if (b == Blocks.dispenser) hasDispenser = true;
                        else if (b == Blocks.tripwire_hook || b == Blocks.sticky_piston || b == Blocks.lever) {
                            hasMechanism = true;
                        }
                    }
                }
            }
            if (mossy >= 18 && (hasDispenser || hasMechanism)) {
                StructureObs obs = new StructureObs(StructureType.JUNGLE_TEMPLE, cx, cz);
                if (obs.isValidRegionOffset()) {
                    synchronized (this) {
                        structures.add(obs);
                    }
                }
            }
        }
    }

    /** 检测 {@code Witchery} 20x20 区块高频网格内的 8 格高站立柳条人（{@code ComponentWickerMan}）干草巨像。 */
    private void detectWitcheryWickerMan(World world, int cx, int cz, int bx, int bz) {
        int[] wg = resolveWitcheryGrid();
        StructureObs probe = new StructureObs(StructureType.WITCHERY_WICKER_MAN, cx, cz, wg[0], wg[1]);
        if (!probe.isValidRegionOffset()) return;

        // 快速探针：在 local 1..11 地表高度带抽样检测是否存在干草块
        boolean hitHay = false;
        int approxTop = Math.max(60, Math.min(130, world.getTopSolidOrLiquidBlock(bx + 6, bz + 6)));
        int yLo = Math.max(50, approxTop - 12);
        int yHi = Math.min(160, approxTop + 10);
        for (int dx = 1; dx <= 11 && !hitHay; dx += 2) {
            for (int dz = 1; dz <= 11 && !hitHay; dz += 2) {
                for (int y = yLo; y <= yHi; y += 2) {
                    if (world.getBlock(bx + dx, y, bz + dz) == Blocks.hay_block) {
                        hitHay = true;
                        break;
                    }
                }
            }
        }
        if (!hitHay) return;

        int hayCount = 0;
        int minY = 256;
        int maxY = -1;
        for (int dx = 0; dx <= 12; dx++) {
            for (int dz = 0; dz <= 12; dz++) {
                for (int y = yLo - 2; y <= yHi + 4; y++) {
                    if (world.getBlock(bx + dx, y, bz + dz) == Blocks.hay_block) {
                        hayCount++;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
        }
        // ComponentWickerMan 为 8 格高的站立干草巨像（约 26 块干草，跨度 >= 6 层），可完全区分村庄低矮干草堆！
        if (hayCount >= 20 && (maxY - minY) >= 5) {
            synchronized (this) {
                structures.add(probe);
            }
        }
    }

    /** 检测 {@code VillageNames} 冰雪群系雪屋（雪块穹顶 + 地毯 + 工作台 + 熔炉 + 红石火把/冰窗组合签名）。 */
    private void detectGtnhIgloo(World world, int cx, int cz, int bx, int bz) {
        StructureObs probe = new StructureObs(StructureType.GTNH_IGLOO, cx, cz);
        if (!probe.isValidRegionOffset()) return;

        int snowBlocks = 0;
        boolean hasCarpet = false;
        boolean hasTable = false;
        boolean hasFurnace = false;
        boolean hasTorchOrIce = false;
        int approxTop = Math.max(60, Math.min(130, world.getTopSolidOrLiquidBlock(bx + 4, bz + 4)));
        int yLo = Math.max(52, approxTop - 10);
        int yHi = Math.min(145, approxTop + 6);

        for (int dx = 0; dx <= 10; dx++) {
            for (int dz = 0; dz <= 10; dz++) {
                for (int y = yLo; y <= yHi; y++) {
                    Block b = world.getBlock(bx + dx, y, bz + dz);
                    if (b == Blocks.snow) snowBlocks++;
                    else if (b == Blocks.carpet) hasCarpet = true;
                    else if (b == Blocks.crafting_table) hasTable = true;
                    else if (b == Blocks.furnace || b == Blocks.lit_furnace) hasFurnace = true;
                    else if (b == Blocks.redstone_torch || b == Blocks.ice) hasTorchOrIce = true;
                }
            }
        }
        if (snowBlocks >= 18 && hasCarpet && hasTable && hasFurnace && hasTorchOrIce) {
            synchronized (this) {
                structures.add(probe);
            }
        }
    }

    /** 检测 {@code VillageNames} 海洋群系海底神殿中心区块（Y=46..59 海晶石/海晶灯包裹的 2x2x2 共 8 块金块核心）。 */
    private void detectGtnhOceanMonument(World world, int cx, int cz, int bx, int bz) {
        StructureObs probe = new StructureObs(StructureType.GTNH_OCEAN_MONUMENT, cx, cz);
        if (!probe.isValidRegionOffset()) return;

        int goldBlocks = 0;
        int prismarineOrLantern = 0;
        for (int dx = 3; dx <= 12; dx++) {
            for (int dz = 3; dz <= 12; dz++) {
                for (int y = 46; y <= 59; y++) {
                    Block b = world.getBlock(bx + dx, y, bz + dz);
                    if (b == null || b == Blocks.air || b == Blocks.water || b == Blocks.flowing_water) continue;
                    if (b == Blocks.gold_block) {
                        goldBlocks++;
                    } else {
                        String reg = safeBlockName(b);
                        if (reg.contains("prismarine") || reg.contains("sealantern") || reg.contains("sea_lantern")) {
                            prismarineOrLantern++;
                        }
                    }
                }
            }
        }
        if (goldBlocks >= 8 && prismarineOrLantern >= 16) {
            synchronized (this) {
                structures.add(probe);
            }
        }
    }

    /** 当城镇木牌与旗帜缺失时，通过检测村庄起始组件 {@code ComponentVillageStartPiece} 标志性的 2x2x3 封闭水井竖井与井顶盖兜底识别村庄。 */
    private void detectFallbackVillageWell(World world, int cx, int cz, int bx, int bz) {
        int[] vg = resolveGtnhVillageGrid();
        StructureObs probe = (vg[0] == 1)
                ? new StructureObs(StructureType.GTNH_VILLAGE, cx, cz, vg[1], vg[2])
                : new StructureObs(StructureType.VILLAGE, cx, cz);
        if (!probe.isValidRegionOffset()) return;

        // ComponentVillageStartPiece 起始 6x6 水井严格生成于 (cx*16 + 2, cz*16 + 2)，中心 2x2 水柱位于 local (4..5, 4..5)
        for (int wx = 3; wx <= 10; wx++) {
            for (int wz = 3; wz <= 10; wz++) {
                int topY = world.getTopSolidOrLiquidBlock(bx + wx, bz + wz);
                if (topY < 55 || topY > 130) continue;
                for (int wy = topY - 6; wy <= topY - 1; wy++) {
                    if (!isWater2x2(world, bx + wx, wy, bz + wz)) continue;
                    if (!isWater2x2(world, bx + wx, wy - 1, bz + wz)) continue;
                    if (!isWater2x2(world, bx + wx, wy - 2, bz + wz)) continue;
                    if (hasWellWallRingAndRoof(world, bx + wx, wy, bz + wz)) {
                        recordVillageCandidate(cx, cz, false);
                        return;
                    }
                }
            }
        }
    }

    /** 判断指定水平起点 {@code (x, z)} 在高度 {@code y} 处是否为完整的 2x2 水面。 */
    private static boolean isWater2x2(World world, int x, int y, int z) {
        return isWaterBlock(world.getBlock(x, y, z))
                && isWaterBlock(world.getBlock(x + 1, y, z))
                && isWaterBlock(world.getBlock(x, y, z + 1))
                && isWaterBlock(world.getBlock(x + 1, y, z + 1));
    }

    private static boolean isWaterBlock(Block b) {
        return b == Blocks.water || b == Blocks.flowing_water;
    }

    /** 校验 2x2 水柱四周由至少 7 块人工井壁方块围合且上方 3..5 格存在非树叶井亭顶盖（彻底区分天然池塘）。 */
    private static boolean hasWellWallRingAndRoof(World world, int x, int waterY, int z) {
        int wallCount = 0;
        int[][] ring = {
                {-1, 0}, {-1, 1}, {2, 0}, {2, 1},
                {0, -1}, {1, -1}, {0, 2}, {1, 2}
        };
        for (int[] d : ring) {
            Block b = world.getBlock(x + d[0], waterY, z + d[1]);
            if (b != null && b != Blocks.air && !isWaterBlock(b)
                    && b != Blocks.dirt && b != Blocks.grass && b != Blocks.sand && b != Blocks.stone) {
                wallCount++;
            }
        }
        if (wallCount < 7) return false;

        int roofCount = 0;
        for (int ry = waterY + 3; ry <= waterY + 5; ry++) {
            for (int dx = 0; dx <= 1; dx++) {
                for (int dz = 0; dz <= 1; dz++) {
                    Block rb = world.getBlock(x + dx, ry, z + dz);
                    if (rb != null && rb != Blocks.air && !rb.isLeaves(world, x + dx, ry, z + dz)) {
                        roofCount++;
                    }
                }
            }
        }
        return roofCount >= 3;
    }

    /** 安全读取方块的注册表小写名称（异常时回退空串，避免未知模组方块中断区块扫描）。 */
    private static String safeBlockName(Block b) {
        try {
            Object name = Block.blockRegistry.getNameForObject(b);
            return name != null ? name.toString().toLowerCase(Locale.ROOT) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 通过反射读取客户端加载的 GTNH {@code VillageNames} 实时新村庄网格参数：
     * 返回 {@code [isNewVillageGen (1/0), spacing, offsetRange]}（GTNH 2.9.x 默认值为 {@code [1, 50, 20]}）。
     */
    public static int[] resolveGtnhVillageGrid() {
        int[] cached = cachedVnVillageGrid;
        if (cached != null) return cached;
        try {
            Class<?> cls = Class.forName("astrotibs.villagenames.config.village.VillageGeneratorConfigHandler");
            boolean active = cls.getField("newVillageGenerator").getBoolean(null);
            if (!active) {
                int[] res = {0, 32, 24};
                cachedVnVillageGrid = res;
                return res;
            }
            int median = cls.getField("newVillageSpacingMedian").getInt(null);
            int spread = cls.getField("newVillageSpacingSpread").getInt(null);
            int minSep = Math.max(1, median - spread);
            int spacing = Math.max(minSep + 1, median + spread);
            int offsetRange = Math.max(1, spacing - minSep);
            int[] res = {1, spacing, offsetRange};
            cachedVnVillageGrid = res;
            return res;
        } catch (Throwable ignored) {
            int[] res = {0, 32, 24};
            cachedVnVillageGrid = res;
            return res;
        }
    }

    /** 读取 Witchery {@code worldGenFrequency}（GTNH 2.9.x 默认 12 -> spacing=20, offsetRange=12）。 */
    public static int[] resolveWitcheryGrid() {
        int[] cached = cachedWitcheryGrid;
        if (cached != null) return cached;
        try {
            Class<?> cls = Class.forName("com.emoniph.witchery.util.Config");
            Object inst = cls.getMethod("instance").invoke(null);
            int freq = cls.getField("worldGenFrequency").getInt(inst);
            int clamped = Math.max(1, Math.min(64, freq));
            int spacing = 8 + clamped;
            int[] res = {spacing, spacing - 8};
            cachedWitcheryGrid = res;
            return res;
        } catch (Throwable ignored) {
            int[] res = {20, 12};
            cachedWitcheryGrid = res;
            return res;
        }
    }

    /** 读取 LootGames 主世界菱形网格边长（GTNH 2.9.x 默认 rhombus=20 -> bound=37）。 */
    public static int[] resolveLootGamesGrid() {
        int[] cached = cachedLootGamesGrid;
        if (cached != null) return cached;
        try {
            Class<?> cls = Class.forName("ru.timeconqueror.lootgames.common.config.LGConfigs");
            Object general = cls.getField("GENERAL").get(null);
            Field wgField = general.getClass().getField("worldGen");
            Object wg = wgField.get(general);
            Method m = wg.getClass().getMethod("getWorldGenRhombusSize", int.class);
            int rhombus = Math.max(5, ((Number) m.invoke(wg, 0)).intValue());
            int[] res = {rhombus, rhombus * 2 - 3};
            cachedLootGamesGrid = res;
            return res;
        } catch (Throwable ignored) {
            int[] res = {20, 37};
            cachedLootGamesGrid = res;
            return res;
        }
    }

    /** 读取 AE2 主世界陨石网格最小间距（GTNH 2.9.x 默认 707 格）。 */
    public static int resolveAe2MeteoriteDistance() {
        Integer cached = cachedAe2Distance;
        if (cached != null) return cached;
        int dist = 707;
        try {
            Class<?> cls = Class.forName("appeng.core.AEConfig");
            Object inst = cls.getField("instance").get(null);
            String[] entries = (String[]) cls.getField("minMeteoriteDistance").get(inst);
            if (entries != null) {
                for (String e : entries) {
                    if (e == null) continue;
                    String[] parts = e.split("=");
                    if (parts.length == 2 && "0".equals(parts[0].trim())) {
                        dist = Math.max(8, Integer.parseInt(parts[1].trim()));
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        cachedAe2Distance = dist;
        return dist;
    }
}
