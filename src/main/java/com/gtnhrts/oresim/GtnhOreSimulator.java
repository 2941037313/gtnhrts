package com.gtnhrts.oresim;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.oresim.math.GtnhOreSimMath;
import com.gtnhrts.oresim.math.GtnhOreSimMath.OregenMode;
import com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinDef;
import com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll;
import com.gtnhrts.oresim.math.PureXstr;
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
import net.minecraftforge.fluids.Fluid;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Live GTNH 2.9.0 / GT5-Unofficial 5.09.54.265 ore vein and underground oil/gas simulator.
 *
 * <p>Reads the live {@link WorldgenGTOreLayer#sList}, {@link WorldgenQuery}, {@link DimensionDef},
 * {@link GTWorldgenerator#getOregenPattern()}, and {@code GTMod.proxy.mUndergroundOil} registries
 * directly so every planet/dimension, custom modpack vein, and oil fluid matches GTNH 2.9.0 exactly.
 */
public final class GtnhOreSimulator {
    private GtnhOreSimulator() {}

    /** Cached dimension vein pool matching {@code WorldgenQuery.veins().inDimension(dimName)} exactly. */
    public static final class DimensionVeinPool {
        public final String dimName;
        public final int oreVeinChance;
        public final boolean respectsHeights;
        public final List<VeinDef> veins;
        public final int totalWeight;
        public final Map<String, VeinDef> byName;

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
        }
    }

    /** Search result entry for nearest predicted GTNH Ore Vein. */
    public static final class VeinSearchResult {
        public final VeinRoll roll;
        public final double distanceBlocks;

        public VeinSearchResult(VeinRoll roll, double distanceBlocks) {
            this.roll = roll;
            this.distanceBlocks = distanceBlocks;
        }
    }

    /** Exact predicted GTNH Underground Oil/Gas field for a chunk (8x8 chunk grid). */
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

    /** Builds or returns the exact GT5u-filtered vein pool for {@code dimName}. */
    public static DimensionVeinPool getDimensionPool(World world, String dimName) {
        String key = dimName != null ? dimName : "Overworld";
        String cacheKey = key + "@" + com.gtnhrts.client.RtsI18n.activeLanguageCode();
        DimensionVeinPool cached = POOL_CACHE.get(cacheKey);
        if (cached != null) return cached;

        int chance = 80;
        boolean respectsHeights = true;
        try {
            ModDimensionDef def = world != null ? DimensionDef.getDefForWorld(world) : DimensionDef.getDefByName(key);
            if (def != null) {
                chance = def.getOreVeinChance();
                respectsHeights = def.respectsOreVeinHeights();
            }
        } catch (Throwable ignored) {}

        List<VeinDef> list = new ArrayList<>();
        int totalWeight = 0;
        try {
            WorldgenQuery<WorldgenGTOreLayer> query = WorldgenQuery.veins().inDimension(key);
            for (WorldgenGTOreLayer layer : WorldgenGTOreLayer.sList) {
                if (layer == null) continue;
                if (!query.matches(layer)) continue;
                int w = layer.getWeight();
                if (w <= 0) continue;
                VeinDef vd = toVeinDef(layer, key);
                list.add(vd);
                totalWeight += w;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("Failed to build GTNH vein pool for dimension {}", key, t);
        }

        DimensionVeinPool pool = new DimensionVeinPool(key, chance, respectsHeights, list, totalWeight);
        DimensionVeinPool existing = POOL_CACHE.putIfAbsent(cacheKey, pool);
        return existing != null ? existing : pool;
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
                // Boost very dark ores (coal/obsidian/magnetite) slightly so ESP stays readable underground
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
     * Predicts the active GTNH ore vein at ore-chunk {@code (oreseedX, oreseedZ)}.
     *
     * <p>When {@code world} is provided and the center ore chunk is loaded, checks whether attempt 0
     * actually intersects stone/ore (mirroring GT5u's {@code NO_OVERLAP_AIR} retry loop up to
     * {@code GTValues.oreveinMaxPlacementAttempts}). When unloaded, returns attempt 0 directly.
     */
    public static VeinRoll predictVeinAtOreChunk(long worldSeed, int dimId, String dimName,
                                                 int oreseedX, int oreseedZ, World world) {
        DimensionVeinPool pool = getDimensionPool(world, dimName);
        if (pool.veins.isEmpty() || pool.totalWeight <= 0) return null;

        long oreveinSeed = GtnhOreSimMath.computeOreVeinSeed(worldSeed, dimId, oreseedX, oreseedZ);
        if (!GtnhOreSimMath.rollChancePasses(oreveinSeed, pool.oreVeinChance)) {
            return null;
        }

        int maxPlacementAttempts = Math.max(1, Math.min(4, GTValues.oreveinMaxPlacementAttempts));
        boolean centerLoaded = world != null
                && world.getChunkProvider() != null
                && world.getChunkProvider().chunkExists(oreseedX, oreseedZ);

        VeinRoll firstRoll = null;
        for (int attempt = 0; attempt < maxPlacementAttempts; attempt++) {
            VeinRoll roll = GtnhOreSimMath.rollVeinAttempt(
                    oreveinSeed, attempt, pool.veins, pool.totalWeight, oreseedX, oreseedZ);
            if (roll == null) break;
            if (firstRoll == null) firstRoll = roll;
            if (!centerLoaded || !pool.respectsHeights) {
                return roll;
            }
            if (hasStoneOverlapInChunk(world, roll, oreseedX, oreseedZ)) {
                return roll;
            }
        }
        return firstRoll;
    }

    /**
     * Checks whether a vein placement overlaps at least one valid stone/ore voxel in chunk (cx, cz),
     * mirroring GT5u's dryRun check in {@code WorldgenGTOreLayer.executeWorldgenChunkified}.
     */
    private static boolean hasStoneOverlapInChunk(World world, VeinRoll roll, int cx, int cz) {
        int chunkBlockX = cx * 16;
        int chunkBlockZ = cz * 16;
        int lx0 = Math.max(roll.veinWestX, chunkBlockX + 2);
        int lx1 = Math.min(roll.veinEastX, chunkBlockX + 18);
        int lz0 = Math.max(roll.veinNorthZ, chunkBlockZ + 2);
        int lz1 = Math.min(roll.veinSouthZ, chunkBlockZ + 18);
        if (lx0 >= lx1 || lz0 >= lz1) {
            int stoneCount = 0;
            for (int dy = 0; dy < 9; dy++) {
                int y = roll.veinMinY + dy;
                if (y >= 1 && y <= 254 && isStoneOrOre(world, chunkBlockX + 7, y, chunkBlockZ + 9)) {
                    stoneCount++;
                }
            }
            return stoneCount >= 5;
        }
        // Fast check across vein height band in center chunk
        int sampleX = (lx0 + lx1) >> 1;
        int sampleZ = (lz0 + lz1) >> 1;
        for (int dy = -1; dy <= 7; dy++) {
            int y = roll.veinMinY + dy;
            if (y >= 1 && y <= 254 && isStoneOrOre(world, sampleX, y, sampleZ)) {
                return true;
            }
        }
        // Fallback scan of actual predicted positions in this chunk
        List<PredictedOre> check = new ArrayList<>();
        GtnhOreSimMath.simulateVeinInChunk(roll, cx, cz, check);
        for (int i = 0, n = check.size(); i < n; i++) {
            PredictedOre po = check.get(i);
            if (isStoneOrOre(world, po.x, po.y, po.z)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isStoneOrOre(World world, int x, int y, int z) {
        if (world == null || y < 1 || y > 254) return false;
        Block b = world.getBlock(x, y, z);
        if (b == null || b == Blocks.air || b == Blocks.water || b == Blocks.flowing_water
                || b == Blocks.lava || b == Blocks.flowing_lava || b == Blocks.bedrock) {
            return false;
        }
        try {
            if (StoneType.findStoneType(world, x, y, z) != null) return true;
        } catch (Throwable ignored) {}
        try (OreInfo<IOreMaterial> info = OreManager.getOreInfo(world, x, y, z)) {
            if (info != null && info.material != null) return true;
        } catch (Throwable ignored) {}
        return b == Blocks.stone || b == Blocks.netherrack || b == Blocks.end_stone;
    }

    /**
     * Simulates every GTNH ore vein block intersecting chunk {@code (chunkX, chunkZ)}.
     *
     * <p>Note: GT5u populates blocks in {@code [chunkX*16 + 2 .. chunkX*16 + 17]}, matching
     * {@code WorldGenContainer.run()}'s 5x5 ore-chunk neighborhood scan.
     */
    public static List<PredictedOre> simulateChunk(long worldSeed, int dimId, String dimName,
                                                   int chunkX, int chunkZ, World world,
                                                   MinedOreTracker tracker) {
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
                if (b == null || b == Blocks.air || b == Blocks.water || b == Blocks.flowing_water
                        || b == Blocks.lava || b == Blocks.flowing_lava || b == Blocks.bedrock) {
                    continue;
                }
                // If already exposed to air/cave, verify whether it is actually an ore!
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
     * Scans ore chunks around {@code (playerX, playerZ)} within {@code radiusChunks} and returns
     * the nearest matching GTNH ore veins sorted by 2D distance.
     */
    public static List<VeinSearchResult> findNearestVeins(long worldSeed, int dimId, String dimName,
                                                          double playerX, double playerZ,
                                                          int radiusChunks, String query,
                                                          int maxResults, World world) {
        DimensionVeinPool pool = getDimensionPool(world, dimName);
        if (pool.veins.isEmpty() || pool.totalWeight <= 0) {
            return Collections.emptyList();
        }
        String qLower = query != null ? query.trim().toLowerCase() : "";
        OregenMode mode = getActiveOregenMode();

        int centerCx = ((int) Math.floor(playerX)) >> 4;
        int centerCz = ((int) Math.floor(playerZ)) >> 4;
        List<VeinSearchResult> results = new ArrayList<>();

        for (int cx = centerCx - radiusChunks; cx <= centerCx + radiusChunks; cx++) {
            for (int cz = centerCz - radiusChunks; cz <= centerCz + radiusChunks; cz++) {
                if (!GtnhOreSimMath.isOreChunk(cx, cz, mode)) continue;
                VeinRoll roll = predictVeinAtOreChunk(worldSeed, dimId, dimName, cx, cz, world);
                if (roll == null) continue;
                if (!roll.vein.matchesQuery(qLower)) continue;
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
     * Exact client-side predictor matching {@code gregtech.common.UndergroundOil.getPristineAmount(World, int, int)}.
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
     * Scans surrounding 8x8-chunk Underground Oil/Gas regions and returns the richest chunk
     * of each matching oil/gas field sorted by distance.
     *
     * <p>Evaluates each 8x8 region in a single sequential 64-step RNG pass via
     * {@link GtnhOreSimMath#findRichestOilChunkInRegion(PureXstr, int)} (64x faster and bit-exact).</p>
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
