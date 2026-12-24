package com.gtnhrts.features.mining;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.compat.VisualProspectingBridge;
import com.gtnhrts.compat.VisualProspectingBridge.Observation;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PlacementRule;
import com.gtnhrts.features.mining.math.LegacyVeinPool;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.features.mining.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.features.mining.math.PureXstr;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.GtnhVeinObs;
import net.minecraft.client.Minecraft;
import cpw.mods.fml.common.Loader;
import galacticgreg.api.Enums.DimensionType;
import galacticgreg.api.ModDimensionDef;
import galacticgreg.api.enums.DimensionDef;
import gregtech.GTMod;
import gregtech.api.enums.GTValues;
import gregtech.api.enums.StoneType;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.api.objects.GTUODimension;
import gregtech.api.objects.GTUOFluid;
import gregtech.common.GTWorldgenerator;
import gregtech.common.WorldgenGTOreLayer;
import gregtech.common.ores.OreInfo;
import gregtech.common.ores.OreManager;
import gregtech.common.worldgen.WorldgenQuery;
import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.util.StatCollector;
import net.minecraft.world.World;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.fluids.Fluid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GTNH 2.9.0 / GT5-Unofficial 5.09.54.265 实时矿脉与地下石油/天然气模拟器。
 *
 * <p>直接读取运行中的 {@link WorldgenGTOreLayer#sList}、{@link WorldgenQuery}、{@link DimensionDef}、
 * {@link GTWorldgenerator#getOregenPattern()} 以及 {@code GTMod.proxy.mUndergroundOil} 注册表，
 * 确保每个星球/维度、整合包自定义矿脉及地下油气流体与 GTNH 2.9.0 完全一致。
 */
public final class GtnhOreSimulator {
    private GtnhOreSimulator() {}

    /** 与 {@code WorldgenQuery.veins().inDimension(dimName)} 完全一致的维度矿脉池缓存。 */
    public static final class DimensionVeinPool {
        public final String dimName;
        public final int oreVeinChance;
        public final boolean respectsHeights;
        public final List<VeinDef> veins;
        public final int totalWeight;
        public final Map<String, VeinDef> byName;
        final LegacyVeinPool legacy;

        DimensionVeinPool(String dimName, int oreVeinChance, boolean respectsHeights,
                          List<VeinDef> veins, int totalWeight) {
            this.dimName = dimName;
            this.oreVeinChance = oreVeinChance;
            this.respectsHeights = respectsHeights;
            this.veins = Collections.unmodifiableList(veins);
            this.totalWeight = totalWeight;
            Map<String, VeinDef> map = new HashMap<>();
            for (VeinDef v : veins) {
                map.put(v.internalName, v);
            }
            this.byName = Collections.unmodifiableMap(map);
            this.legacy = new LegacyVeinPool(veins);
        }
    }

    /** 最近预测 GTNH 矿脉的搜索结果条目。 */
    public static final class VeinSearchResult {
        public final VeinRoll roll;
        public final double distanceBlocks;

        public VeinSearchResult(VeinRoll roll, double distanceBlocks) {
            this.roll = roll;
            this.distanceBlocks = distanceBlocks;
        }
    }

    /** 单个区块（8x8 区块网格）的精确预测 GTNH 地下石油/天然气储层信息。 */
    public static final class PredictedOilField {
        public final int regionX;
        public final int regionZ;
        public final int chunkX;
        public final int chunkZ;
        public final String fluidRegistry;
        public final String fluidDisplayName;
        public final int pristineAmount;
        public final int litersPerCycle;
        public final int colorRgb;
        public final double distanceBlocks;

        public PredictedOilField(int regionX, int regionZ, int chunkX, int chunkZ,
                                 String fluidRegistry, String fluidDisplayName,
                                 int pristineAmount, int litersPerCycle, int colorRgb,
                                 double distanceBlocks) {
            this.regionX = regionX;
            this.regionZ = regionZ;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.fluidRegistry = fluidRegistry;
            this.fluidDisplayName = fluidDisplayName;
            this.pristineAmount = pristineAmount;
            this.litersPerCycle = litersPerCycle;
            this.colorRgb = colorRgb;
            this.distanceBlocks = distanceBlocks;
        }

        public int centerBlockX() {
            return chunkX * 16 + 8;
        }

        public int centerBlockZ() {
            return chunkZ * 16 + 8;
        }
    }

    private static final ConcurrentHashMap<String, DimensionVeinPool> POOL_CACHE = new ConcurrentHashMap<>();

    public static void clearPoolCache() {
        POOL_CACHE.clear();
    }

    public static OregenMode getActiveOregenMode() {
        try {
            GTWorldgenerator.OregenPattern p = GTWorldgenerator.getOregenPattern();
            if (p == GTWorldgenerator.OregenPattern.AXISSYMMETRICAL) {
                return OregenMode.AXIS_SYMMETRICAL;
            }
        } catch (Throwable ignored) {}
        return OregenMode.EQUAL_SPACING;
    }

    public static String getDimensionName(World world) {
        if (world == null) return "Overworld";
        try {
            String name = DimensionDef.getDimensionName(world);
            if (name != null && !name.isEmpty()) return name;
        } catch (Throwable ignored) {}
        return world.provider != null ? world.provider.getDimensionName() : "Overworld";
    }

    /**
     * 星球的中文名和编号不可靠，按 GT 的注册信息核对实际区块生成器。常规扫描在切换维度时缓存结果。
     * Galacticraft 是可选依赖。独立种子、空间站和小行星带不能套用普通星球的放矿规则。
     */
    static boolean isStandardOrePlanet(World world) {
        if (world == null || world.provider == null || world.provider.dimensionId == 0) return false;
        if (!Loader.isModLoaded("gregtech") || !Loader.isModLoaded("GalacticraftCore")) return false;
        try {
            ModDimensionDef def = DimensionDef.getDefForWorld(world);
            if (def == null || def.getDimensionType() != DimensionType.Planet || !def.generatesOre()) return false;
            Class<?> space = Class.forName("micdoodle8.mods.galacticraft.api.prefab.world.gen.WorldProviderSpace");
            return matchesPlanetProvider(world.provider, space, def.getChunkProviderName());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    /** 只接受沿用 Forge 默认世界种子、且区块生成器与 GT 声明相同的星球。 */
    static boolean matchesPlanetProvider(WorldProvider provider, Class<?> space, String expectedGenerator)
            throws ReflectiveOperationException {
        if (!space.isInstance(provider)
                || provider.getClass().getMethod("getSeed").getDeclaringClass() != WorldProvider.class) return false;
        Object generator = space.getMethod("getChunkProviderClass").invoke(provider);
        return generator instanceof Class<?> type && type.getName().equals(expectedGenerator);
    }

    /** 构建或返回经过 GT5U 精确过滤的 {@code dimName} 维度矿脉池。 */
    public static DimensionVeinPool getDimensionPool(World world, String dimName) {
        String key = dimName != null ? dimName : "Overworld";
        String cacheKey = key + "@" + com.gtnhrts.client.RtsI18n.activeLanguageCode();
        DimensionVeinPool cached = POOL_CACHE.get(cacheKey);
        if (cached != null) return cached;

        int chance = 80;
        boolean respectsHeights = true;
        try {
            ModDimensionDef def = world != null && key.equals(getDimensionName(world))
                    ? DimensionDef.getDefForWorld(world) : DimensionDef.getDefByName(key);
            if (def != null) {
                chance = def.getOreVeinChance();
                respectsHeights = def.respectsOreVeinHeights();
            }
        } catch (Throwable ignored) {}

        List<VeinDef> list = new ArrayList<>();
        int totalWeight = Loader.isModLoaded("gregtech") ? GregTechVeins.collect(key, list) : 0;

        DimensionVeinPool pool = new DimensionVeinPool(key, chance, respectsHeights, list, totalWeight);
        DimensionVeinPool existing = POOL_CACHE.putIfAbsent(cacheKey, pool);
        return existing != null ? existing : pool;
    }

    // JVM 校验 query.matches(layer) 时会解析 GT 的矿层接口，须等到确认已加载 GT 再加载这个类。
    private static final class GregTechVeins {
        static int collect(String key, List<VeinDef> list) {
            int totalWeight = 0;
            try {
                WorldgenQuery<WorldgenGTOreLayer> query = WorldgenQuery.veins().inDimension(key);
                for (WorldgenGTOreLayer layer : WorldgenGTOreLayer.sList) {
                    if (layer == null || !query.matches(layer)) continue;
                    int weight = layer.getWeight();
                    if (weight <= 0) continue;
                    list.add(toVeinDef(layer, key));
                    totalWeight += weight;
                }
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("Failed to build GTNH vein pool for dimension {}", key, t);
            }
            return totalWeight;
        }
    }

    private static VeinDef toVeinDef(WorldgenGTOreLayer layer, String dimName) {
        String rawName = layer.mWorldGenName != null ? layer.mWorldGenName : "";
        String localizedVein = resolveVeinDisplayName(rawName, layer.mPrimary);

        IOreMaterial pri = layer.mPrimary;
        IOreMaterial sec = layer.mSecondary;
        IOreMaterial bet = layer.mBetween;
        IOreMaterial spo = layer.mSporadic;

        return new VeinDef(
                rawName,
                localizedVein,
                layer.getMinY(dimName),
                layer.getMaxY(dimName),
                layer.getWeight(),
                layer.mDensity,
                layer.mSize,
                pri != null ? pri.getId() : -1,
                materialDisplayName(pri),
                materialColorRgb(pri, 0xFFE066),
                sec != null ? sec.getId() : -1,
                materialDisplayName(sec),
                materialColorRgb(sec, 0x66D9FF),
                bet != null ? bet.getId() : -1,
                materialDisplayName(bet),
                materialColorRgb(bet, 0xFF9966),
                spo != null ? spo.getId() : -1,
                materialDisplayName(spo),
                materialColorRgb(spo, 0xC58AFF)
        );
    }

    private static String resolveVeinDisplayName(String rawName, IOreMaterial primary) {
        if (rawName != null && !rawName.isEmpty()) {
            String[] keys = rawName.startsWith("ore.mix.")
                    ? new String[]{rawName, "GT5U." + rawName}
                    : new String[]{"ore.mix." + rawName, "GT5U.ore.mix." + rawName, rawName};
            for (String k : keys) {
                if (StatCollector.canTranslate(k)) {
                    String tr = StatCollector.translateToLocal(k);
                    if (tr != null && !tr.isEmpty() && !tr.equals(k)) {
                        return tr;
                    }
                }
            }
        }
        String clean = rawName != null ? rawName : "";
        if (clean.startsWith("ore.mix.")) {
            clean = clean.substring("ore.mix.".length());
        }
        if (primary != null) {
            String priName = materialDisplayName(primary);
            if (!priName.isEmpty()) {
                return com.gtnhrts.client.RtsI18n.trf("gtnhrts.oresim.vein_name_fmt", "%s Vein", priName);
            }
        }
        return clean;
    }

    public static String materialDisplayName(IOreMaterial mat) {
        if (mat == null) return "";
        try {
            String loc = mat.getLocalizedName();
            if (loc != null && !loc.isEmpty() && !loc.startsWith("gt.")) {
                return loc;
            }
        } catch (Throwable ignored) {}
        try {
            String def = mat.getDefaultLocalName();
            if (def != null && !def.isEmpty()) return def;
        } catch (Throwable ignored) {}
        return mat.getInternalName();
    }

    public static int materialColorRgb(IOreMaterial mat, int fallback) {
        if (mat == null) return fallback;
        try {
            short[] rgba = mat.getRGBA();
            if (rgba != null && rgba.length >= 3) {
                int r = Math.max(40, Math.min(255, rgba[0] & 0xFF));
                int g = Math.max(40, Math.min(255, rgba[1] & 0xFF));
                int b = Math.max(40, Math.min(255, rgba[2] & 0xFF));
                // 适度提亮极暗色矿石（煤矿/黑曜石/磁铁矿），使地下 ESP 透视轮廓保持清晰易读
                if (r + g + b < 180) {
                    r = Math.min(255, r + 55);
                    g = Math.min(255, g + 55);
                    b = Math.min(255, b + 55);
                }
                return (r << 16) | (g << 8) | b;
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    /**
     * 后台预热时 world 为 null，只算首次抽取。客户端显示或选矿时再结合探矿记录和已加载的地形。
     */
    public static VeinRoll predictVeinAtOreChunk(long worldSeed, int dimId, String dimName,
                                                 int oreseedX, int oreseedZ, World world) {
        DimensionVeinPool pool = getDimensionPool(world, dimName);
        if (pool.veins.isEmpty() || pool.totalWeight <= 0) return null;

        long seed = GtnhOreSimMath.computeOreVeinSeed(worldSeed, dimId, oreseedX, oreseedZ);
        if (!GtnhOreSimMath.rollChancePasses(seed, pool.oreVeinChance)) return null;
        VeinRoll first = GtnhOreSimMath.rollVeinAttempt(seed, 0, pool.veins, pool.totalWeight, oreseedX, oreseedZ);
        if (world == null || first == null) return first;
        Observation observation = VisualProspectingBridge.getVein(world, dimId, oreseedX, oreseedZ);
        return resolvePlacement(first, pool, world, observation, scannedVein(world, dimId, oreseedX, oreseedZ),
                terrainCoverage(world, oreseedX, oreseedZ), MiningManager.get().placementRule(worldSeed, dimId));
    }

    static GtnhVeinObs scannedVein(World world, int dimId, int x, int z) {
        if (world == null || !world.isRemote || world.provider == null || world.provider.dimensionId != dimId) return null;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld != world || !mc.func_152345_ab()) return null;
        GtnhVeinObs vein = MiningManager.get().getSeedCracker().getScanner().getVein(dimId, x, z);
        // GT 普通矿脉固定九层。跨多个高度带的样本不足以确定这次放矿位置。
        return vein != null && vein.observedMaxY - vein.observedMinY <= 8 ? vein : null;
    }

    public static int placementAttempts() {
        return Math.min(GTValues.oreveinAttempts, GTValues.oreveinMaxPlacementAttempts);
    }

    enum TerrainCoverage { UNLOADED, PARTIAL, COMPLETE }

    /** GT 在区块原点偏移 +2 到 +17 处放矿，完整预检还需要东、南、东南三个区块。 */
    static TerrainCoverage terrainCoverage(World world, int x, int z) {
        if (loadedChunk(world, x, z) == null) return TerrainCoverage.UNLOADED;
        return loadedChunk(world, x + 1, z) != null && loadedChunk(world, x, z + 1) != null
                && loadedChunk(world, x + 1, z + 1) != null ? TerrainCoverage.COMPLETE : TerrainCoverage.PARTIAL;
    }

    static VeinRoll resolvePlacement(VeinRoll first, DimensionVeinPool pool, World world,
                                     Observation observation, GtnhVeinObs scan, TerrainCoverage terrain, PlacementRule rule) {
        int x = first.oreseedX;
        int z = first.oreseedZ;
        // GT 分别限制抽取次数和地形不适合时的重试次数，不能把重试上限写死为四次。
        int attempts = placementAttempts();
        boolean checkHeight = terrain != TerrainCoverage.UNLOADED && pool.respectsHeights;
        if (!pool.respectsHeights) {
            scan = null;
            rule = PlacementRule.CURRENT;
        }
        if (rule == PlacementRule.CURRENT && !checkHeight && observation == null && scan == null) return first;
        LegacyVeinPool legacy = world != null && world.provider != null
                && LegacyVeinPool.supports(world.provider.dimensionId) ? pool.legacy : null;
        return VeinPlacementResolver.choose(attempts, first, pool.veins, pool.totalWeight, legacy, rule,
                observation, scan, checkHeight ? roll -> GtnhOreSimMath.anyOreInChunk(roll, x, z,
                        (bx, by, bz, role) -> isStoneOrOre(world, bx, by, bz)) : null,
                // 没有探矿记录且完整放矿区域内无合法落点时，不能再把首抽当成矿脉。
                // 探明过的矿可能只剩边缘，只有整条矿脉高度带都为空才排除它。
                roll -> observation == null ? terrain == TerrainCoverage.COMPLETE : knownEmptyBand(world, roll));
    }

    private static Chunk loadedChunk(World world, int cx, int cz) {
        if (world == null || world.getChunkProvider() == null || !world.getChunkProvider().chunkExists(cx, cz)) return null;
        Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
        // 1.7.10 客户端对未到达的区块也返回 chunkExists=true，并提供一个空占位区块。
        return chunk != null && chunk.isChunkLoaded && !chunk.isEmpty() ? chunk : null;
    }

    public static boolean isSurveyChunkLoaded(World world, int blockX, int blockZ) {
        return loadedChunk(world, blockX >> 4, blockZ >> 4) != null;
    }

    private static boolean knownEmptyBand(World world, VeinRoll roll) {
        int low = Math.max(0, roll.veinMinY - 1) >> 4;
        int high = Math.min(255, roll.veinMinY + 7) >> 4;
        for (int cx = roll.veinWestX >> 4; cx <= (roll.veinEastX - 1) >> 4; cx++) {
            for (int cz = roll.veinNorthZ >> 4; cz <= (roll.veinSouthZ - 1) >> 4; cz++) {
                Chunk chunk = loadedChunk(world, cx, cz);
                if (chunk == null) return false;
                ExtendedBlockStorage[] sections = chunk.getBlockStorageArray();
                for (int y = low; y <= high && y < sections.length; y++) {
                    if (sections[y] != null && !sections[y].isEmpty()) return false;
                }
            }
        }
        return true;
    }

    public static boolean isStoneOrOre(World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 254) return false;
        Block b = world.getBlock(x, y, z);
        return !excludedBlock(b) && isHostRockOrOre(world, x, y, z, b);
    }

    private static boolean excludedBlock(Block b) {
        return b == null || b == Blocks.air || b == Blocks.water || b == Blocks.flowing_water
                || b == Blocks.lava || b == Blocks.flowing_lava || b == Blocks.bedrock;
    }

    private static boolean isHostRockOrOre(World world, int x, int y, int z, Block b) {
        try {
            if (StoneType.findStoneType(world, x, y, z) != null) return true;
        } catch (Throwable ignored) {}
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) return true;
        } catch (Throwable ignored) {}
        return b == Blocks.stone || b == Blocks.netherrack || b == Blocks.end_stone;
    }

    /**
     * 模拟与区块 {@code (chunkX, chunkZ)} 相交的所有 GTNH 矿脉矿石方块。
     *
     * <p>注意：GT5U 在 {@code [chunkX*16 + 2 .. chunkX*16 + 17]} 偏移范围内填充方块，
     * 与 {@code WorldGenContainer.run()} 的 5x5 矿脉区块邻域扫描完全一致。
     */
    public static List<PredictedOre> simulateChunk(long worldSeed, int dimId, String dimName,
                                                   int chunkX, int chunkZ, World world,
                                                   MinedOreTracker tracker) {
        return simulateChunk(worldSeed, dimId, dimName, chunkX, chunkZ, world, tracker, isStandardOrePlanet(world));
    }

    static List<PredictedOre> simulateChunk(long worldSeed, int dimId, String dimName, int chunkX, int chunkZ,
                                            World world, MinedOreTracker tracker, boolean checkHostRock) {
        List<PredictedOre> raw = new ArrayList<>();
        OregenMode mode = getActiveOregenMode();

        for (int ox = chunkX - 2; ox <= chunkX + 2; ox++) {
            for (int oz = chunkZ - 2; oz <= chunkZ + 2; oz++) {
                if (!GtnhOreSimMath.isOreChunk(ox, oz, mode)) continue;
                VeinRoll roll = predictVeinAtOreChunk(worldSeed, dimId, dimName, ox, oz, world);
                if (roll != null) {
                    GtnhOreSimMath.simulateVeinInChunk(roll, chunkX, chunkZ, raw);
                }
            }
        }

        if (raw.isEmpty() || world == null) {
            return raw;
        }

        List<PredictedOre> filtered = new ArrayList<>(raw.size());
        for (int i = 0, n = raw.size(); i < n; i++) {
            PredictedOre po = raw.get(i);
            if (tracker != null && tracker.isResolved(dimId, po.packPos())) {
                continue;
            }
            if (world.blockExists(po.x, po.y, po.z)) {
                Block b = world.getBlock(po.x, po.y, po.z);
                if (excludedBlock(b)) continue;
                // 月球泥土和月岩共用方块 ID。按 GT 注册的石种复核，未加载的点留待后续扫描。
                if (checkHostRock && !isHostRockOrOre(world, po.x, po.y, po.z, b)) continue;
                // 若该位置已暴露在空气/洞穴旁，则实体验证其是否确实生成为了矿石！
                if (isExposedToAir(world, po.x, po.y, po.z) && !isActualGtOre(world, po.x, po.y, po.z)) {
                    if (tracker != null) {
                        tracker.markResolved(dimId, po.x, po.y, po.z);
                    }
                    continue;
                }
            }
            filtered.add(po);
        }
        return filtered;
    }

    public static boolean isActualGtOre(World world, int x, int y, int z) {
        if (world == null) return false;
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            return info != null && info.material != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isExposedToAir(World world, int x, int y, int z) {
        return isAirOrLiquid(world, x + 1, y, z)
                || isAirOrLiquid(world, x - 1, y, z)
                || isAirOrLiquid(world, x, y + 1, z)
                || isAirOrLiquid(world, x, y - 1, z)
                || isAirOrLiquid(world, x, y, z + 1)
                || isAirOrLiquid(world, x, y, z - 1);
    }

    private static boolean isAirOrLiquid(World world, int x, int y, int z) {
        if (y < 0 || y > 255 || !world.blockExists(x, y, z)) return false;
        Block b = world.getBlock(x, y, z);
        return b == null || b == Blocks.air || b.getMaterial().isLiquid();
    }

    /**
     * 扫描 {@code (playerX, playerZ)} 周围 {@code radiusChunks} 区块半径内的矿脉区块，
     * 并按二维平面距离升序返回最近的匹配 GTNH 矿脉。
     */
    public static List<VeinSearchResult> findNearestVeins(long worldSeed, int dimId, String dimName,
                                                          double playerX, double playerZ,
                                                          int radiusChunks, String query,
                                                          int maxResults, World world) {
        String qLower = query != null ? query.trim().toLowerCase(java.util.Locale.ROOT) : "";
        return searchVeins(worldSeed, dimId, dimName, playerX, playerZ, radiusChunks, maxResults, world,
                roll -> roll.vein.matchesQuery(qLower));
    }

    public static List<VeinSearchResult> findNextMatchingVein(long worldSeed, int dimId, String dimName,
            double playerX, double playerZ, int radiusChunks, VeinDef selected, Set<Long> exhausted, World world) {
        return searchVeins(worldSeed, dimId, dimName, playerX, playerZ, radiusChunks, 1, world,
                continuationFilter(selected, exhausted));
    }

    static Predicate<VeinRoll> continuationFilter(VeinDef selected, Set<Long> exhausted) {
        return roll -> (selected == roll.vein || (!selected.internalName.isEmpty()
                && selected.internalName.equals(roll.vein.internalName)))
                && !exhausted.contains(GtnhOreSimMath.packChunkPos(roll.oreseedX, roll.oreseedZ));
    }

    private static List<VeinSearchResult> searchVeins(long worldSeed, int dimId, String dimName,
            double playerX, double playerZ, int radiusChunks, int maxResults, World world, Predicate<VeinRoll> accepts) {
        DimensionVeinPool pool = getDimensionPool(world, dimName);
        if (pool.veins.isEmpty() || pool.totalWeight <= 0) {
            return Collections.emptyList();
        }
        OregenMode mode = getActiveOregenMode();

        int centerCx = ((int) Math.floor(playerX)) >> 4;
        int centerCz = ((int) Math.floor(playerZ)) >> 4;
        List<VeinSearchResult> results = new ArrayList<>();

        for (int cx = centerCx - radiusChunks; cx <= centerCx + radiusChunks; cx++) {
            for (int cz = centerCz - radiusChunks; cz <= centerCz + radiusChunks; cz++) {
                if (!GtnhOreSimMath.isOreChunk(cx, cz, mode)) continue;
                VeinRoll roll = predictVeinAtOreChunk(worldSeed, dimId, dimName, cx, cz, world);
                if (roll == null) continue;
                if (!accepts.test(roll)) continue;
                double dx = roll.centerBlockX() - playerX;
                double dz = roll.centerBlockZ() - playerZ;
                double dist = Math.sqrt(dx * dx + dz * dz);
                results.add(new VeinSearchResult(roll, dist));
            }
        }

        results.sort(Comparator.comparingDouble(r -> r.distanceBlocks));
        if (results.size() > maxResults) {
            return new ArrayList<>(results.subList(0, maxResults));
        }
        return results;
    }

    /**
     * 与 {@code gregtech.common.UndergroundOil.getPristineAmount(World, int, int)} 逐位一致的纯客户端地下油气储量预测器。
     */
    public static PredictedOilField predictOilAtChunk(long worldSeed, int dimId, int chunkX, int chunkZ,
                                                      double playerX, double playerZ) {
        try {
            if (GTMod.proxy == null || GTMod.proxy.mUndergroundOil == null) return null;
            GTUODimension uoDim = GTMod.proxy.mUndergroundOil.GetDimension(dimId);
            if (uoDim == null) return null;

            int regX = chunkX >> 3;
            int regZ = chunkZ >> 3;
            long oilSeed = worldSeed + (long) dimId * 2L + (long) regX + 8267L * (long) regZ;
            PureXstr rng = new PureXstr(oilSeed);
            GTUOFluid uoFluid = uoDim.getRandomFluid(rng);
            if (uoFluid == null) return null;
            Fluid fluid = uoFluid.getFluid();
            if (fluid == null) return null;

            int baseAmount = uoFluid.getRandomAmount(rng);
            int skip = ((chunkX & 7) << 3) | (chunkZ & 7);
            for (int i = 0; i < skip; i++) {
                rng.next(24);
            }
            int pristineAmount = (int) ((float) baseAmount * (0.75F + rng.nextFloat() / 2.0F));
            int litersPerCycle = pristineAmount > 5000 ? (pristineAmount / 5000) : 0;

            String regName = uoFluid.Registry != null ? uoFluid.Registry : fluid.getName();
            String displayName = fluid.getLocalizedName(new net.minecraftforge.fluids.FluidStack(fluid, 1000));
            if (displayName == null || displayName.isEmpty()) displayName = regName;

            double dx = (chunkX * 16 + 8) - playerX;
            double dz = (chunkZ * 16 + 8) - playerZ;
            double dist = Math.sqrt(dx * dx + dz * dz);

            int color = resolveOilColor(regName, fluid);
            return new PredictedOilField(regX, regZ, chunkX, chunkZ, regName, displayName,
                    pristineAmount, litersPerCycle, color, dist);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 扫描周围 8x8 区块地下油气区域，并按距离排序返回每个匹配油气田储量最丰富的峰值区块。
     *
     * <p>通过 {@link GtnhOreSimMath#findRichestOilChunkInRegion(PureXstr, int)} 在单次顺序 64 步随机数推演中
     * 评估整个 8x8 区域（速度提升 64 倍且逐位精确一致）。</p>
     */
    public static List<PredictedOilField> findNearestOilFields(long worldSeed, int dimId,
                                                               double playerX, double playerZ,
                                                               int radiusRegions, String query,
                                                               int maxResults) {
        GTUODimension uoDim;
        try {
            if (GTMod.proxy == null || GTMod.proxy.mUndergroundOil == null) return Collections.emptyList();
            uoDim = GTMod.proxy.mUndergroundOil.GetDimension(dimId);
            if (uoDim == null) return Collections.emptyList();
        } catch (Throwable t) {
            return Collections.emptyList();
        }

        String qLower = query != null ? query.trim().toLowerCase() : "";
        int centerRegX = (((int) Math.floor(playerX)) >> 4) >> 3;
        int centerRegZ = (((int) Math.floor(playerZ)) >> 4) >> 3;
        List<PredictedOilField> results = new ArrayList<>();
        Map<Fluid, String> localizedNameCache = new HashMap<>();
        Map<Fluid, Integer> colorCache = new HashMap<>();

        for (int rx = centerRegX - radiusRegions; rx <= centerRegX + radiusRegions; rx++) {
            for (int rz = centerRegZ - radiusRegions; rz <= centerRegZ + radiusRegions; rz++) {
                try {
                    long oilSeed = worldSeed + (long) dimId * 2L + (long) rx + 8267L * (long) rz;
                    PureXstr rng = new PureXstr(oilSeed);
                    GTUOFluid uoFluid = uoDim.getRandomFluid(rng);
                    if (uoFluid == null) continue;
                    Fluid fluid = uoFluid.getFluid();
                    if (fluid == null) continue;

                    int baseAmount = uoFluid.getRandomAmount(rng);
                    long packed = GtnhOreSimMath.findRichestOilChunkInRegion(rng, baseAmount);
                    if (packed < 0L) continue;

                    int bestIdx = (int) (packed >>> 32);
                    int bestPristine = (int) (packed & 0xFFFFFFFFL);
                    int litersPerCycle = bestPristine / 5000;
                    if (litersPerCycle <= 0) continue;

                    String regName = uoFluid.Registry != null ? uoFluid.Registry : fluid.getName();
                    String displayName = localizedNameCache.get(fluid);
                    if (displayName == null) {
                        displayName = fluid.getLocalizedName(new net.minecraftforge.fluids.FluidStack(fluid, 1000));
                        if (displayName == null || displayName.isEmpty()) displayName = regName;
                        localizedNameCache.put(fluid, displayName);
                    }
                    if (!qLower.isEmpty()) {
                        String hay = (regName + " " + displayName).toLowerCase();
                        if (!hay.contains(qLower)) continue;
                    }

                    int chunkX = (rx << 3) + (bestIdx >> 3);
                    int chunkZ = (rz << 3) + (bestIdx & 7);
                    double dx = (chunkX * 16 + 8) - playerX;
                    double dz = (chunkZ * 16 + 8) - playerZ;
                    double dist = Math.sqrt(dx * dx + dz * dz);

                    Integer cachedColor = colorCache.get(fluid);
                    int color;
                    if (cachedColor != null) {
                        color = cachedColor;
                    } else {
                        color = resolveOilColor(regName, fluid);
                        colorCache.put(fluid, color);
                    }
                    results.add(new PredictedOilField(rx, rz, chunkX, chunkZ, regName, displayName,
                            bestPristine, litersPerCycle, color, dist));
                } catch (Throwable ignored) {}
            }
        }

        results.sort(Comparator.comparingDouble(r -> r.distanceBlocks));
        if (results.size() > maxResults) {
            return new ArrayList<>(results.subList(0, maxResults));
        }
        return results;
    }

    private static int resolveOilColor(String regName, Fluid fluid) {
        String lower = regName != null ? regName.toLowerCase() : "";
        if (lower.contains("gas")) return 0x66EEFF;
        if (lower.contains("heavy")) return 0x8A5A2B;
        if (lower.contains("light")) return 0xE8C84A;
        if (lower.contains("oil")) return 0xC4943A;
        if (lower.contains("lava")) return 0xFF5A24;
        if (lower.contains("water")) return 0x3A8BFF;
        int fc = fluid != null ? fluid.getColor() : 0xFFFFFF;
        return (fc & 0xFFFFFF) == 0xFFFFFF ? 0x55DDAA : (fc & 0xFFFFFF);
    }
}
