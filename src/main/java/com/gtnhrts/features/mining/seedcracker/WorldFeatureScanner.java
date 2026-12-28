package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.GtnhOreSimulator.DimensionVeinPool;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.BiomeObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.DungeonObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityMobSpawner;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.Chunk;

import java.nio.file.Path;
import java.util.ArrayDeque;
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
 *   <li><b>LootGames 地下解谜地牢</b>（{@code LootGamesWorldGen}：通过区块中心的谜题大师、激活器或棋盘识别玩法）</li>
 *   <li><b>AE2 陨石</b>（{@code MeteoriteWorldGen}：通过原始天石包围的核心天石箱 {@code TileSkyChest} {@code O(1)} 采集方块级坐标，单颗提供 18.3 bits 熵！）</li>
 *   <li><b>VillageNames 雪屋 &amp; 海底神殿</b>、<b>Witchery 柳条人</b>（20ch 高频网格）以及兼容原版神殿</li>
 *   <li><b>GTNH 大型矿脉</b>（矿脉中心区块处的真实矿种组合与高度带）及生物群系采样点</li>
 * </ul>
 */
public final class WorldFeatureScanner {
    private static final int MAX_CHUNKS_PER_TICK = 2;
    static final int MAX_BIOME_SAMPLES = 32;
    private static final int MAX_RADAR_CHUNKS = 8192;

    /** 懒加载缓存的客户端模组结构网格参数（VillageNames / Witchery），避免重复反射。 */
    private static volatile int[] cachedVnVillageGrid;
    private static volatile int[] cachedWitcheryGrid;
    private DimensionStructures rules;
    private final Set<StructureObs> fieldOnly = new LinkedHashSet<>();
    private static final int[] CENTER = { 8 * 16 + 8 };

    private SeedScanStore store;
    // 历史总数可恢复。本次连接仍需重读区块，刷新地表高度和上次尚未同步的方块。
    private final Set<Long> surveyHistory = new HashSet<>();
    private final Set<Long> scannedChunks = new HashSet<>();
    private final Set<StructureObs> structures = new LinkedHashSet<>();
    private final Set<StructureObs> manualStructures = new HashSet<>();
    // 雷达独立保留近期区块中心，不改变反推样本的数量和权重。
    private final Map<Long, BiomeObs> exploredBiomes = new LinkedHashMap<>();
    private long surveyRevision;
    private final Map<StructureObs, LootGame> lootGames = new HashMap<>();

    // 雷达用方块坐标，反推仍使用原始结构区块。附魔室不作为反推约束。
    private final Map<StructureObs, BlockPos3> anchors = new HashMap<>();
    private final Map<Long, List<BlockPos3>> enchantRooms = new HashMap<>();
    // 随群系记录淘汰，每个区块缓存 256 列，避免用区块中心的高度代替山坡上另一处目标。
    private final Map<Long, byte[]> surfaceHeights = new HashMap<>();

    public synchronized BlockPos3 anchor(StructureObs obs) { return anchors.get(obs); }

    public synchronized int surfaceAt(int x, int z) {
        byte[] heights = surfaceHeights.get(GtnhOreSimMath.packChunkPos(x >> 4, z >> 4));
        if (heights == null) return -1;
        int height = Byte.toUnsignedInt(heights[((z & 15) << 4) | (x & 15)]);
        return height == 0 ? -1 : height;
    }

    public synchronized List<BlockPos3> enchantingTables() {
        List<BlockPos3> tables = new ArrayList<>();
        enchantRooms.values().forEach(tables::addAll);
        return tables;
    }

    public synchronized LootGame lootGame(StructureObs obs) {
        return lootGames.getOrDefault(obs, LootGame.UNKNOWN);
    }

    public synchronized long surveyRevision() { return surveyRevision; }
    public synchronized List<BiomeObs> exploredBiomes() { return List.copyOf(exploredBiomes.values()); }
    public synchronized BiomeObs exploredAt(int cx, int cz) {
        return exploredBiomes.get(GtnhOreSimMath.packChunkPos(cx, cz));
    }

    public synchronized boolean manual(StructureObs obs) { return manualStructures.contains(obs); }

    private synchronized void observed(StructureObs obs, BlockPos3 pos) {
        if (manualStructures.remove(obs)) structures.remove(obs);
        if (structures.add(obs)) surveyRevision++;
        if (pos != null && !pos.equals(anchors.put(obs, pos))) surveyRevision++;
    }
    /** 记录高置信度（同时具备城镇木牌+城镇旗帜）的村庄区块键值，用于淘汰毗邻次级道路木牌。 */
    private final Set<Long> highConfidenceVillages = new HashSet<>();
    private record VeinCell(int dimension, int x, int z) {}
    private final Map<VeinCell, GtnhVeinObs> gtnhVeins = new LinkedHashMap<>();
    private long veinRevision;
    private GtnhVeinObs lastChange;
    private final Set<BiomeObs> biomes = new LinkedHashSet<>();
    private final TerrainSurvey terrain = new TerrainSurvey();
    private NaturalSurvey natural = new NaturalSurvey();
    private final ArrayDeque<OreRecheck> oreRechecks = new ArrayDeque<>();
    private record OreRecheck(int cx, int cz, int due) {}

    synchronized NaturalSurvey.Prepared naturalSamples() { return natural.prepare(); }
    public synchronized int originOres() { return natural.prepare().ores().originCount(); }
    public synchronized int rockSamples() { return natural.rockCount(); }
    public synchronized List<OilSpringObs> getOilSprings() { return natural.springs(); }
    public synchronized List<BlockPos3> surfaceOil() { return natural.surfaceOil(); }
    public synchronized Block oilBlock() { return natural.oilBlock(); }

    /** 找油只读已加载区块的高度图，不改完整地质扫描的进度或开关。 */
    public synchronized boolean scanSurfaceOil(World world, int cx, int cz) {
        if (lastDimId != 0 || world == null || world.provider == null || world.provider.dimensionId != lastDimId
                || natural.oilBlock() == null || world.getChunkProvider() == null
                || !world.getChunkProvider().chunkExists(cx, cz)) return false;
        Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
        if (chunk == null || !chunk.isChunkLoaded || chunk.isEmpty()) return false;
        if (natural.observeOil(world, chunk)) surveyRevision++;
        return true;
    }

    public synchronized boolean removeOilSpring(OilSpringObs spring) {
        if (!natural.removeSpring(spring)) return false;
        surveyRevision++;
        return true;
    }
    public synchronized boolean supportsSmallOres() { return lastDimId == 0 && natural.supportsOres(); }
    private final Set<DungeonObs> dungeons = new LinkedHashSet<>();

    private int lastDimId = Integer.MIN_VALUE;
    private int scanCursor = 0;
    public boolean scansSurface() { return rules != null && rules.surface(); }
    public boolean predicts(StructureType type) { return rules != null && rules.predicts(type); }
    public boolean hasPredictions() { return rules != null && rules.hasPredictions(); }
    private record VillageRecheck(int cx, int cz, int due) {}
    private final ArrayDeque<VillageRecheck> villageRechecks = new ArrayDeque<>();
    private int scanTick;

    public synchronized void openObservations(Path directory, String worldKey, int dimension) {
        if (store != null || (lastDimId != Integer.MIN_VALUE && dimension != lastDimId)) return;
        Path path = SeedScanStore.file(directory, worldKey, dimension);
        if (path == null) return;
        lastDimId = dimension;
        store = new SeedScanStore(path, dimension);
        store.load(this);
    }

    public synchronized void saveObservations(boolean flush) {
        if (store != null) store.save(this, flush);
    }

    long observationRevision() { return surveyRevision + veinRevision; }

    SeedScanStore.Data snapshot(int dimension) {
        var data = new SeedScanStore.Data();
        data.version = 1;
        data.dimension = dimension;
        data.chunks = List.copyOf(surveyHistory);
        data.structures = new ArrayList<>();
        for (StructureObs s : radarStructures()) {
            var entry = new SeedScanStore.Structure();
            entry.observation = s;
            entry.manual = manualStructures.contains(s);
            entry.highConfidence = highConfidenceVillages.contains(GtnhOreSimMath.packChunkPos(s.chunkX, s.chunkZ));
            entry.fieldOnly = fieldOnly.contains(s);
            entry.anchor = anchors.get(s);
            entry.game = lootGames.get(s);
            data.structures.add(entry);
        }
        data.veins = getGtnhVeins();
        data.biomes = getBiomes();
        data.dungeons = getDungeons();
        data.radar = new ArrayList<>(exploredBiomes.size());
        exploredBiomes.forEach((key, center) ->
                data.radar.add(new SeedScanStore.RadarChunk(center, surfaceHeights.get(key))));
        data.tables = enchantingTables();
        terrain.copyTo(data);
        natural.copyTo(data);
        return data;
    }

    void restore(SeedScanStore.Data data) {
        surveyHistory.addAll(data.chunks);
        for (var entry : data.structures) {
            StructureObs s = entry.observation;
            (entry.fieldOnly ? fieldOnly : structures).add(s);
            if (entry.manual) manualStructures.add(s);
            if (entry.highConfidence) highConfidenceVillages.add(GtnhOreSimMath.packChunkPos(s.chunkX, s.chunkZ));
            if (entry.anchor != null) anchors.put(s, entry.anchor);
            if (entry.game != null) lootGames.put(s, entry.game);
        }
        for (var v : data.veins) gtnhVeins.put(new VeinCell(v.dimId, v.oreseedX, v.oreseedZ), v);
        biomes.addAll(data.biomes);
        dungeons.addAll(data.dungeons);
        if (data.radar != null) {
            for (int i = Math.max(0, data.radar.size() - MAX_RADAR_CHUNKS); i < data.radar.size(); i++) {
                var sample = data.radar.get(i);
                if (sample == null || sample.center == null) continue;
                long key = GtnhOreSimMath.packChunkPos(sample.center.blockX >> 4, sample.center.blockZ >> 4);
                exploredBiomes.put(key, sample.center);
                byte[] heights = sample.columns();
                if (heights != null) surfaceHeights.put(key, heights);
            }
        }
        if (data.tables != null) {
            for (BlockPos3 table : data.tables) {
                if (table == null || table.y < 0 || table.y > 255) continue;
                long key = GtnhOreSimMath.packChunkPos(table.x >> 4, table.z >> 4);
                enchantRooms.computeIfAbsent(key, ignored -> new ArrayList<>()).add(table);
            }
        }
        terrain.restore(data);
        natural.restore(data);
        surveyRevision++;
        lastChange = null;
        veinRevision++;
    }

    public synchronized void clear() {
        surveyHistory.clear();
        scannedChunks.clear();
        villageRechecks.clear();
        scanTick = 0;
        rules = null;
        fieldOnly.clear();
        structures.clear();
        manualStructures.clear();
        lootGames.clear();
        anchors.clear();
        surfaceHeights.clear();
        enchantRooms.clear();
        exploredBiomes.clear();
        surveyRevision++;
        highConfidenceVillages.clear();
        gtnhVeins.clear();
        lastChange = null;
        veinRevision++;
        biomes.clear();
        terrain.clear();
        natural = new NaturalSurvey();
        oreRechecks.clear();
        dungeons.clear();
        scanCursor = 0;
        lastDimId = Integer.MIN_VALUE;
    }

    /** 根据当前客户端加载的整合包配置构造具有精确实时网格参数的结构观测。 */
    public StructureObs configuredStructure(StructureType type, int chunkX, int chunkZ) {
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
            int spacing = rules != null && rules.lootSpacing() > 0 ? rules.lootSpacing() : type.spacing;
            return new StructureObs(type, chunkX, chunkZ, spacing, spacing * 2 - 3);
        }
        if (type == StructureType.AE2_METEORITE) {
            int grid = rules == null ? type.spacing : rules.meteoriteDistance();
            int margin = Math.max(1, grid / 10);
            return new StructureObs(StructureType.AE2_METEORITE, chunkX, chunkZ, grid, Math.max(1, grid - 2 * margin));
        }
        return new StructureObs(type, chunkX, chunkZ);
    }

    public synchronized void addManualStructure(StructureObs obs) {
        if (obs != null && obs.isValidRegionOffset()) {
            if (structures.add(obs)) {
                fieldOnly.remove(obs);
                manualStructures.add(obs);
                surveyRevision++;
            }
            // 手动录入的村庄观测视为高置信度锚点，防止被邻近自动扫描到的低置信度水井覆盖
            if (obs.type == StructureType.GTNH_VILLAGE || obs.type == StructureType.VILLAGE) {
                highConfidenceVillages.add(GtnhOreSimMath.packChunkPos(obs.chunkX, obs.chunkZ));
            }
        }
    }

    public synchronized boolean removeStructure(StructureObs obs) {
        if (obs == null) return false;
        // 删除结构观测时同步移除对应的高置信度村庄区块标记
        if (obs.type == StructureType.VILLAGE || obs.type == StructureType.GTNH_VILLAGE) {
            highConfidenceVillages.remove(GtnhOreSimMath.packChunkPos(obs.chunkX, obs.chunkZ));
            villageRechecks.removeIf(check -> check.cx() == obs.chunkX && check.cz() == obs.chunkZ);
        }
        manualStructures.remove(obs);
        if (!structures.remove(obs)) return false;
        lootGames.remove(obs);
        anchors.remove(obs);
        surveyRevision++;
        return true;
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
        if (obs == null || !biomes.remove(obs)) return false;
        surveyRevision++;
        return true;
    }

    /** 雷达也显示生成规则未知的现场记录。它们不参与种子反推。 */
    public synchronized List<StructureObs> radarStructures() {
        var result = getStructures();
        result.addAll(fieldOnly);
        return result;
    }

    private synchronized void recordModStructure(StructureObs obs, BlockPos3 pos) {
        if (predicts(obs.type) && obs.isValidRegionOffset()) {
            observed(obs, pos);
        } else if (!structures.contains(obs)) {
            boolean added = fieldOnly.add(obs);
            if (!pos.equals(anchors.put(obs, pos)) || added) surveyRevision++;
        }
    }

    public synchronized List<StructureObs> getStructures() {
        return new ArrayList<>(structures);
    }

    public synchronized List<GtnhVeinObs> getGtnhVeins() {
        return new ArrayList<>(gtnhVeins.values());
    }

    public synchronized int dimensionId() {
        return lastDimId == Integer.MIN_VALUE ? 0 : lastDimId;
    }

    public synchronized TerrainProfile getTerrain() {
        return terrain.snapshot();
    }

    /** 手动扫描和被动扫描共享维度边界，跨维度不复用同坐标的已扫描标记。 */
    public synchronized void identifyWorld(World world) {
        if (world == null || world.provider == null) return;
        int dim = world.provider.dimensionId;
        if (dim != lastDimId || rules == null) {
            if (lastDimId != Integer.MIN_VALUE && dim != lastDimId) {
                saveObservations(true);
                store = null;
                clear();
            }
            lastDimId = dim;
            rules = DimensionStructures.load(dim, GtnhOreSimulator.getDimensionName(world));
            if (dim == 0) natural.identify(world);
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
        return surveyHistory.size();
    }

    /** 当 SeedCracker 扫描激活时，每客户端 tick 调用一次。 */
    public void tickScan(Minecraft mc) {
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) return;
        World world = mc.theWorld;
        int dimId = world.provider != null ? world.provider.dimensionId : 0;
        if (dimId != lastDimId) identifyWorld(world);

        int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
        int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
        // 联机时牌子文本和旗帜可能晚于区块到达。只补查一次，不重新扫描矿石。
        scanTick++;
        for (int i = 0; i < MAX_CHUNKS_PER_TICK && !villageRechecks.isEmpty(); i++) {
            VillageRecheck check = villageRechecks.peekFirst();
            if (check.due() > scanTick) break;
            villageRechecks.removeFirst();
            if (!world.getChunkProvider().chunkExists(check.cx(), check.cz())) {
                synchronized (this) {
                    scannedChunks.remove(GtnhOreSimMath.packChunkPos(check.cx(), check.cz()));
                }
                continue;
            }
            Chunk loaded = world.getChunkFromChunkCoords(check.cx(), check.cz());
            if (loaded != null && loaded.isChunkLoaded && !loaded.isEmpty()) {
                inspectChunkTileEntities(world, loaded, check.cx(), check.cz(), true);
            }
        }
        // 点击谜题大师后同一区块会换成激活器或棋盘，不能等到重新加载区块才更新玩法。
        if (mc.thePlayer.ticksExisted % 10 == 0) {
            refreshLootGame(world, pcx, pcz);
        }
        int radius = 5;
        int side = radius * 2 + 1;
        int total = side * side;

        int scannedThisTick = 0;
        // 部分服务器的小矿数据晚于方块到达。原点附近只补读一次，仍计入每帧扫描预算。
        if (dimId == 0 && !oreRechecks.isEmpty() && oreRechecks.peekFirst().due <= scanTick) {
            var retry = oreRechecks.removeFirst();
            if (world.getChunkProvider().chunkExists(retry.cx, retry.cz)) {
                Chunk loaded = world.getChunkFromChunkCoords(retry.cx, retry.cz);
                if (loaded != null && loaded.isChunkLoaded && !loaded.isEmpty()) {
                    surveyGround(world, loaded, retry.cx, retry.cz);
                    scannedThisTick++;
                } else scannedChunks.remove(GtnhOreSimMath.packChunkPos(retry.cx, retry.cz));
            } else scannedChunks.remove(GtnhOreSimMath.packChunkPos(retry.cx, retry.cz));
        }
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
            if (!scanSingleChunk(world, dimId, chunk, cx, cz)) continue;
            if (dimId == 0 && natural.supportsOres() && NaturalSurvey.nearOrigin(cx, cz)) {
                oreRechecks.addLast(new OreRecheck(cx, cz, scanTick + 40));
            }
            if (scansSurface() && VillageSurvey.start(cx, cz, resolveGtnhVillageGrid(), false).isValidRegionOffset()) {
                villageRechecks.addLast(new VillageRecheck(cx, cz, scanTick + 40));
            }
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

    private synchronized void surveyGround(World world, Chunk chunk, int cx, int cz) {
        if (natural.observe(world, chunk, cx, cz)) surveyRevision++;
    }

    private boolean scanSingleChunk(World world, int dimId, Chunk chunk, int cx, int cz) {
        BiomeGenBase center = null;
        synchronized (this) {
            // 非主世界只读取服务器发来的群系，不用主世界的地形生成器推算行星群系。
            if (dimId == 0) {
                center = terrain.observe(chunk);
                if (center == null) return false;
            } else {
                var sample = com.gtnhrts.compat.ChunkBiomeReader.sample(chunk, CENTER);
                if (sample != null) center = sample[0];
            }
            if (center != null) {
                long key = GtnhOreSimMath.packChunkPos(cx, cz);
                BiomeObs previous = exploredBiomes.get(key);
                if (previous == null || previous.biomeId != center.biomeID) {
                    exploredBiomes.put(key, new BiomeObs(cx * 16 + 8, cz * 16 + 8, center.biomeID));
                    if (exploredBiomes.size() > MAX_RADAR_CHUNKS) {
                        long oldest = exploredBiomes.keySet().iterator().next();
                        exploredBiomes.remove(oldest);
                        surfaceHeights.remove(oldest);
                    }
                    surveyRevision++;
                }
                byte[] heights = surfaceHeights.computeIfAbsent(key, ignored -> new byte[256]);
                boolean changed = false;
                for (int i = 0; i < heights.length; i++) {
                    byte height = (byte) Math.min(255, chunk.getHeightValue(i & 15, i >> 4));
                    if (heights[i] != height) {
                        heights[i] = height;
                        changed = true;
                    }
                }
                if (changed) surveyRevision++;
                if (biomes.size() < MAX_BIOME_SAMPLES && (cx & 1) == 0 && (cz & 1) == 0) {
                    if (biomes.add(new BiomeObs(cx * 16 + 8, cz * 16 + 8, center.biomeID))) surveyRevision++;
                }
            }
            long chunkKey = GtnhOreSimMath.packChunkPos(cx, cz);
            scannedChunks.add(chunkKey);
            if (surveyHistory.add(chunkKey)) surveyRevision++;
        }

        if (dimId == 0) surveyGround(world, chunk, cx, cz);
        // 激活器是普通方块，只遍历 TileEntity 会漏掉已抽取玩法的地牢。
        inspectLootGame(world, chunk, cx, cz);
        if (scansSurface()) inspectEnchantRooms(chunk, cx, cz);
        boolean foundVillageFromTiles = inspectChunkTileEntities(world, chunk, cx, cz, false);
        if (scansSurface() && !foundVillageFromTiles) detectFallbackVillageWell(world, chunk, cx, cz);

        // 3. 若当前区块是矿脉中心区块，则尝试识别其中的 GTNH 大型矿脉！
        try {
            OregenMode mode = GtnhOreSimulator.getActiveOregenMode();
            if (GtnhOreSimMath.isOreChunk(cx, cz, mode)) {
                detectGtnhVeinInOreChunk(world, dimId, cx, cz);
            }
        } catch (LinkageError ignored) {
            // 轻量级开发客户端环境下可能未安装可选依赖 GregTech5u
        }

        if (scansSurface()) detectSurfaceStructures(world, cx, cz, center);
        return true;
    }

    /**
     * 扫描单个已加载区块的 {@code chunkTileEntityMap}（复杂度 {@code O(tiles)}，无需遍历 65,536 个方块）：
     * 一次性提取刷怪笼地牢、{@code VillageNames} 城镇中心木牌/旗帜与 {@code AE2} 陨石天石箱。
     *
     * @return 若通过城镇中心木牌或旗帜确认当前区块为村庄起始区块则返回 {@code true}
     */
    private boolean inspectChunkTileEntities(World world, Chunk chunk, int cx, int cz, boolean villageOnly) {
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
                    if (!villageOnly) inspectDungeonFloor(world, te.xCoord, te.yCoord, te.zCoord);
                    continue;
                }
                // 资源维度也可能生成带村牌的村庄或天然陨石，观测只归当前扫描器。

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

                // GTNH AE2 陨石核心天石箱：appeng.tile.storage.TileSkyChest（须被原始陨石天石包围以排除玩家搬回家的箱子）
                if (!villageOnly && (teCls.equals("appeng.tile.storage.TileSkyChest") || teClsLower.endsWith("tileskychest"))) {
                    if (verifyNaturalAe2MeteoriteChest(world, te.xCoord, te.yCoord, te.zCoord)) {
                        StructureObs obs = StructureObs.ae2MeteoriteBlock(
                                te.xCoord, te.zCoord, rules.meteoriteDistance());
                        recordModStructure(obs, new BlockPos3(te.xCoord, te.yCoord, te.zCoord));
                    }
                }
            }

            if (townSigns != null || banners != null) {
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
                    TileEntitySign sign = townSigns.get(0);
                    if (recordVillageCandidate(cx, cz, hasBanner, new BlockPos3(sign.xCoord, sign.yCoord, sign.zCoord))) {
                        detectedVillage = true;
                    }
                } else if (banners != null && !banners.isEmpty()) {
                    // 若城镇木牌被破坏但城镇旗帜仍在：校验旗帜在区块内偏移 >= 2 且周围存在 VillageNames 彩块/彩陶城镇中心地基
                    for (TileEntity b : banners) {
                        if ((b.xCoord >> 4) == cx && (b.zCoord >> 4) == cz
                                && (b.xCoord & 15) >= 2 && (b.zCoord & 15) >= 2
                                && hasTownCenterDecorNear(world, b.xCoord, b.yCoord, b.zCoord)) {
                            if (recordVillageCandidate(cx, cz, false, new BlockPos3(b.xCoord, b.yCoord, b.zCoord))) {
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
    private boolean recordVillageCandidate(int cx, int cz, boolean highConfidence, BlockPos3 center) {
        return recordVillageCandidate(VillageSurvey.start(cx, cz, resolveGtnhVillageGrid(), false), highConfidence, center);
    }

    private synchronized boolean recordVillageCandidate(StructureObs obs, boolean highConfidence, BlockPos3 center) {
        int cx = obs.chunkX, cz = obs.chunkZ;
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
                    if (manualStructures.contains(existing) || existing.type != obs.type) return true;
                    if (highConfidence || !anchors.containsKey(existing)) observed(existing, center);
                    if (highConfidence) highConfidenceVillages.add(exKey);
                    return true;
                }
                if (highConfidence && !exHigh) {
                    it.remove();
                    anchors.remove(existing);
                    manualStructures.remove(existing);
                    surveyRevision++;
                    highConfidenceVillages.remove(exKey);
                } else {
                    return false;
                }
            }
        }

        observed(obs, center);
        if (highConfidence) {
            highConfidenceVillages.add(GtnhOreSimMath.packChunkPos(cx, cz));
        }
        return true;
    }

    /** 只读取已同步的区块，不请求加载，也不触发谜题。 */
    public void refreshLootGame(World world, int cx, int cz) {
        if (world.provider.dimensionId != lastDimId || !world.getChunkProvider().chunkExists(cx, cz)) return;
        Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
        if (chunk != null && chunk.isChunkLoaded && !chunk.isEmpty()) inspectLootGame(world, chunk, cx, cz);
    }

    public void refreshEnchantRooms(World world, int cx, int cz) {
        if (world.provider.dimensionId != lastDimId || !world.getChunkProvider().chunkExists(cx, cz)) return;
        Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
        if (chunk != null && chunk.isChunkLoaded && !chunk.isEmpty()) inspectEnchantRooms(chunk, cx, cz);
    }

    private void inspectEnchantRooms(Chunk chunk, int cx, int cz) {
        // DungeonsEnchant 在附魔台正上方五格放萤石。直接读方块，不依赖联机时方块实体同步的先后顺序。
        // 地牢首层 Y=50，逐层下降 10 格。标准山地配置的附魔室在第二层。
        List<BlockPos3> found = null;
        for (int y = 50; y >= 10; y -= 10) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (chunk.getBlock(x, y, z) != Blocks.enchanting_table
                            || chunk.getBlock(x, y + 5, z) != Blocks.glowstone) continue;
                    if (found == null) found = new ArrayList<>(1);
                    found.add(new BlockPos3(cx * 16 + x, y, cz * 16 + z));
                }
            }
        }
        long key = GtnhOreSimMath.packChunkPos(cx, cz);
        synchronized (this) {
            if (found == null) {
                if (enchantRooms.remove(key) != null) surveyRevision++;
            } else if (!found.equals(enchantRooms.put(key, found))) surveyRevision++;
        }
    }

    private void inspectLootGame(World world, Chunk chunk, int cx, int cz) {
        int x = cx * 16 + 8, z = cz * 16 + 8;
        // 未开启时谜题大师在地板上方 3 格，抽取后激活器和游戏板都在地板上方 1 格。
        for (int y = 4; y <= 120; y++) {
            Block block = chunk.getBlock(8, y, 8);
            if (block == null || block == Blocks.air || !block.getClass().getName().startsWith("ru.timeconqueror.lootgames.")) continue;
            String id = safeBlockName(block);
            LootGame game = LootGame.identify(id);
            if ("lootgames:smart_subordinate".equals(id)) {
                // 棋盘左上角主控距中心为半个棋盘加一圈边框，最大扫雷棋盘会跨区块。
                for (int d = 2; d <= 10; d++) {
                    if (!world.getChunkProvider().chunkExists((x - d) >> 4, (z - d) >> 4)) break;
                    String corner = safeBlockName(world.getBlock(x - d, y, z - d));
                    if (corner.endsWith("_master")) {
                        game = LootGame.identify(corner);
                        if (game != LootGame.UNKNOWN) break;
                    }
                }
            }
            if (game == LootGame.UNKNOWN) continue;
            int floor = y - (game == LootGame.UNOPENED ? 3 : 1);
            if (!hasDungeonFloor(chunk, floor)) continue;
            synchronized (this) {
                StructureObs room = configuredStructure(StructureType.LOOTGAMES_DUNGEON, cx, cz);
                recordModStructure(room, new BlockPos3(x, y, z));
                if (lootGames.put(room, game) != game) surveyRevision++;
            }
            return;
        }
    }

    /** 只数房间地砖，棋盘本身不能作为天然地牢的证据。 */
    private static boolean hasDungeonFloor(Chunk chunk, int y) {
        int bricks = 0;
        for (int x = 6; x <= 10; x += 2) {
            for (int z = 6; z <= 10; z += 2) {
                if ("lootgames:lootgamesdungeonwall".equals(safeBlockName(chunk.getBlock(x, y, z))) && ++bricks >= 4)
                    return true;
            }
        }
        return false;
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
                if (dungeons.add(new DungeonObs(sx, sy, sz, cobble, mossy))) surveyRevision++;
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

        int ceiling = 135;
        if (pool.respectsHeights) {
            for (VeinDef vein : pool.veins) ceiling = Math.max(ceiling, vein.maxY + 8);
        } else {
            ceiling = 255;
        }
        ceiling = Math.min(255, ceiling);
        for (int x = baseX + 2; x < baseX + 16; x += 2) {
            for (int z = baseZ + 2; z < baseZ + 16; z += 2) {
                for (int y = 0; y <= ceiling; y++) {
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
        boolean tied = false;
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
                if (mId < 0) continue;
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
            if (pool.respectsHeights && !VeinEvidence.possibleLayer(v, vMin, vMax)) continue;

            int pri = matCounts.getOrDefault(v.primaryId, 0);
            int sec = matCounts.getOrDefault(v.secondaryId, 0);
            int score = matched + distinctPresent * 16 + (pri > 0 && sec > 0 ? 24 : 0);
            if (score > bestScore) {
                bestScore = score;
                tied = false;
                bestVein = v;
                bestMatchedBlocks = matched;
                bestMinY = vMin;
                bestMaxY = vMax;
            } else if (score == bestScore && bestVein != null && !v.internalName.equals(bestVein.internalName)) {
                tied = true;
            }
        }

        // 材料无法区分同分的两种矿脉时，不能按注册顺序猜一个交给求解器。
        if (!tied && bestVein != null && bestMatchedBlocks >= 24 && bestMinY <= bestMaxY) {
            GtnhVeinObs obs = new GtnhVeinObs(dimId, dimName, oreseedX, oreseedZ,
                    bestVein.internalName, bestMinY, bestMaxY, bestMatchedBlocks);
            synchronized (this) {
                VeinCell cell = new VeinCell(dimId, oreseedX, oreseedZ);
                GtnhVeinObs previous = gtnhVeins.get(cell);
                if (previous == null || obs.matchedOreBlocks > previous.matchedOreBlocks
                        || !VeinEvidence.usable(previous, dimId, pool.respectsHeights, pool.byName.get(previous.veinInternalName))) {
                    gtnhVeins.put(cell, obs);
                    lastChange = obs;
                    veinRevision++;
                }
            }
        }
    }

    private void detectSurfaceStructures(World world, int cx, int cz, BiomeGenBase biome) {
        int bx = cx * 16;
        int bz = cz * 16;
        String bName = biome != null && biome.biomeName != null ? biome.biomeName.toLowerCase(Locale.ROOT) : "";

        // 1. Witchery 柳条人（20x20 区块高频网格，6x8x5 干草块雕像在 4 个朝向下均 100% 落在 (cx, cz) 的 local 0..12 内！）
        detectWitcheryWickerMan(world, cx, cz, bx, bz);

        // 2. VillageNames 雪屋（VNMapGenIgloo，在 RWG / BOP / 默认世界均启用，7x5x8 雪屋严格起点在 (cx*16, cz*16)）
        if (bName.contains("ice") || bName.contains("snow") || bName.contains("cold")
                || bName.contains("frost") || bName.contains("arctic") || bName.contains("taiga")
                || (biome != null && biome.getEnableSnow()) || bName.contains("雪")) {
            detectGtnhIgloo(world, cx, cz, bx, bz);
        }

        // 3. VillageNames 海底神殿（StructureOceanMonument，中心区块 Y=48..58 含海晶石包裹的 2x2x2 金块核心）
        if (bName.contains("ocean") || bName.contains("海洋")) {
            detectGtnhOceanMonument(world, cx, cz, bx, bz);
        }

        // 5. 沙漠神殿（同时兼容原版橙/蓝羊毛与 GTNH VillageNames 替换为染色硬化粘土的 1.8+ 样式，要求中心竖井在当前区块）
        if (bName.contains("desert") || bName.contains("lush desert") || bName.contains("oasis") || bName.contains("沙漠")) {
            int coloredTerracottaOrWool = 0;
            int sandstone = 0;
            BlockPos3 pyramid = null;
            for (int dx = 0; dx < 16; dx += 2) {
                for (int dz = 0; dz < 16; dz += 2) {
                    for (int y = 50; y <= 82; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.stained_hardened_clay || b == Blocks.wool) {
                            int meta = world.getBlockMetadata(bx + dx, y, bz + dz);
                            if (meta == 1 || meta == 11) {
                                coloredTerracottaOrWool++;
                                if (meta == 11 && dx >= 8 && dx <= 12 && dz >= 8 && dz <= 12) {
                                    pyramid = new BlockPos3(bx + dx, y, bz + dz);
                                }
                            }
                        } else if (b == Blocks.sandstone) {
                            sandstone++;
                        } else if (b == Blocks.stone_pressure_plate) {
                            pyramid = new BlockPos3(bx + dx, y, bz + dz);
                        }
                    }
                }
            }
            if (pyramid == null) {
                // 检查 (10, y, 10) 中心蓝色十字或地下压力板精确坐标
                for (int y = 50; y <= 72; y++) {
                    Block cb = world.getBlock(bx + 10, y, bz + 10);
                    if (cb == Blocks.stone_pressure_plate
                            || ((cb == Blocks.stained_hardened_clay || cb == Blocks.wool)
                            && world.getBlockMetadata(bx + 10, y, bz + 10) == 11)) {
                        pyramid = new BlockPos3(bx + 10, y, bz + 10);
                        break;
                    }
                }
            }
            if (coloredTerracottaOrWool >= 6 && sandstone >= 25 && pyramid != null) {
                StructureObs obs = new StructureObs(StructureType.DESERT_PYRAMID, cx, cz);
                if (obs.isValidRegionOffset()) {
                    observed(obs, pyramid);
                }
            }
        }

        // 6. 女巫小屋
        if (bName.contains("swamp") || bName.contains("bayou") || bName.contains("bog") || bName.contains("沼泽")) {
            BlockPos3 cauldron = null;
            boolean hasTable = false;
            int sprucePlanks = 0;
            for (int dx = 0; dx < 12; dx++) {
                for (int dz = 0; dz < 12; dz++) {
                    for (int y = 62; y <= 76; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.cauldron) cauldron = new BlockPos3(bx + dx, y, bz + dz);
                        else if (b == Blocks.crafting_table) hasTable = true;
                        else if (b == Blocks.planks && world.getBlockMetadata(bx + dx, y, bz + dz) == 1) {
                            sprucePlanks++;
                        }
                    }
                }
            }
            if (cauldron != null && hasTable && sprucePlanks >= 12) {
                StructureObs obs = new StructureObs(StructureType.WITCH_HUT, cx, cz);
                if (obs.isValidRegionOffset()) {
                    observed(obs, cauldron);
                }
            }
        }

        // 7. 丛林神庙
        if (bName.contains("jungle") || bName.contains("rainforest") || bName.contains("tropics") || bName.contains("丛林")) {
            int mossy = 0;
            BlockPos3 mechanism = null;
            for (int dx = 0; dx < 15; dx += 2) {
                for (int dz = 0; dz < 15; dz += 2) {
                    for (int y = 55; y <= 95; y++) {
                        Block b = world.getBlock(bx + dx, y, bz + dz);
                        if (b == Blocks.mossy_cobblestone) mossy++;
                        else if (b == Blocks.dispenser || b == Blocks.tripwire_hook || b == Blocks.sticky_piston || b == Blocks.lever) {
                            mechanism = new BlockPos3(bx + dx, y, bz + dz);
                        }
                    }
                }
            }
            if (mossy >= 18 && mechanism != null) {
                StructureObs obs = new StructureObs(StructureType.JUNGLE_TEMPLE, cx, cz);
                if (obs.isValidRegionOffset()) {
                    observed(obs, mechanism);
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

        BlockPos3 base = null;
        int hayCount = 0;
        int minY = 256;
        int maxY = -1;
        for (int dx = 0; dx <= 12; dx++) {
            for (int dz = 0; dz <= 12; dz++) {
                for (int y = yLo - 2; y <= yHi + 4; y++) {
                    if (world.getBlock(bx + dx, y, bz + dz) == Blocks.hay_block) {
                        hayCount++;
                        if (y < minY) {
                            minY = y;
                            base = new BlockPos3(bx + dx, y, bz + dz);
                        }
                        if (y > maxY) maxY = y;
                    }
                }
            }
        }
        // ComponentWickerMan 为 8 格高的站立干草巨像（约 26 块干草，跨度 >= 6 层），可完全区分村庄低矮干草堆！
        if (hayCount >= 20 && (maxY - minY) >= 5) {
            observed(probe, base);
        }
    }

    /** 检测 {@code VillageNames} 冰雪群系雪屋（雪块穹顶 + 地毯 + 工作台 + 熔炉 + 红石火把/冰窗组合签名）。 */
    private void detectGtnhIgloo(World world, int cx, int cz, int bx, int bz) {
        StructureObs probe = new StructureObs(StructureType.GTNH_IGLOO, cx, cz);
        if (!probe.isValidRegionOffset()) return;

        int snowBlocks = 0;
        BlockPos3 carpet = null;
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
                    else if (b == Blocks.carpet) carpet = new BlockPos3(bx + dx, y, bz + dz);
                    else if (b == Blocks.crafting_table) hasTable = true;
                    else if (b == Blocks.furnace || b == Blocks.lit_furnace) hasFurnace = true;
                    else if (b == Blocks.redstone_torch || b == Blocks.ice) hasTorchOrIce = true;
                }
            }
        }
        if (snowBlocks >= 18 && carpet != null && hasTable && hasFurnace && hasTorchOrIce) {
            observed(probe, carpet);
        }
    }

    /** 检测 {@code VillageNames} 海洋群系海底神殿中心区块（Y=46..59 海晶石/海晶灯包裹的 2x2x2 共 8 块金块核心）。 */
    private void detectGtnhOceanMonument(World world, int cx, int cz, int bx, int bz) {
        StructureObs probe = new StructureObs(StructureType.GTNH_OCEAN_MONUMENT, cx, cz);
        if (!probe.isValidRegionOffset()) return;

        BlockPos3 core = null;
        int goldBlocks = 0;
        int prismarineOrLantern = 0;
        for (int dx = 3; dx <= 12; dx++) {
            for (int dz = 3; dz <= 12; dz++) {
                for (int y = 46; y <= 59; y++) {
                    Block b = world.getBlock(bx + dx, y, bz + dz);
                    if (b == null || b == Blocks.air || b == Blocks.water || b == Blocks.flowing_water) continue;
                    if (b == Blocks.gold_block) {
                        goldBlocks++;
                        core = new BlockPos3(bx + dx, y, bz + dz);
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
            observed(probe, core);
        }
    }

    /** 当城镇木牌与旗帜缺失时，通过检测村庄起始组件 {@code ComponentVillageStartPiece} 标志性的 2x2x3 封闭水井竖井与井顶盖兜底识别村庄。 */
    private void detectFallbackVillageWell(World world, Chunk chunk, int cx, int cz) {
        int[] grid = resolveGtnhVillageGrid();
        int bx = cx << 4, bz = cz << 4;
        // 资源服可能沿用原版村庄。只有井的位置、深度和井亭都吻合时才采用原版网格。
        if (lastDimId != 0) {
            StructureObs classic = VillageSurvey.start(cx, cz, grid, true);
            if (classic.isValidRegionOffset()) {
                int waterY = VillageSurvey.classicWellY((x, y, z) -> {
                    Block b = chunk.getBlock(x, y, z);
                    if (isWaterBlock(b)) return VillageSurvey.Part.WATER;
                    if (b == Blocks.cobblestone || b == Blocks.sandstone) return VillageSurvey.Part.MASONRY;
                    if (b == Blocks.fence) return VillageSurvey.Part.POST;
                    return VillageSurvey.Part.OTHER;
                }, chunk.getTopFilledSegment() + 15);
                if (waterY >= 0) {
                    recordVillageCandidate(classic, true, new BlockPos3(bx + 4, waterY, bz + 4));
                    return;
                }
            }
        }
        if (!VillageSurvey.start(cx, cz, grid, false).isValidRegionOffset()) return;

        // 兼容 VillageNames 调整过位置和材质的井。
        for (int wx = 3; wx <= 10; wx++) {
            for (int wz = 3; wz <= 10; wz++) {
                int topY = world.getTopSolidOrLiquidBlock(bx + wx, bz + wz);
                if (topY < 55 || topY > 130) continue;
                for (int wy = topY - 6; wy <= topY - 1; wy++) {
                    if (!isWater2x2(world, bx + wx, wy, bz + wz)) continue;
                    if (!isWater2x2(world, bx + wx, wy - 1, bz + wz)) continue;
                    if (!isWater2x2(world, bx + wx, wy - 2, bz + wz)) continue;
                    if (hasWellWallRingAndRoof(world, bx + wx, wy, bz + wz)) {
                        recordVillageCandidate(cx, cz, false, new BlockPos3(bx + wx, wy, bz + wz));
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

}
