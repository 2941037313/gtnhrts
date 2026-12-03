package com.gtnhrts.oresim.math;

import java.util.List;

/**
 * Pure headless implementation of GTNH 2.9.0 / GT5-Unofficial 5.09.54.265 ore vein generation math.
 *
 * <p>Zero Minecraft or GregTech runtime imports — executes identically both inside live GTNH 2.9.0
 * and inside standalone JUnit 5 tests (and inside SeedCracker worker threads).
 */
public final class GtnhOreSimMath {
    private GtnhOreSimMath() {}

    public enum OregenMode {
        EQUAL_SPACING,
        AXIS_SYMMETRICAL
    }

    public enum OreRole {
        PRIMARY,
        SECONDARY,
        BETWEEN,
        SPORADIC
    }

    /** Immutable vein definition extracted from {@code WorldgenGTOreLayer} for a specific dimension. */
    public static final class VeinDef {
        public final String internalName;
        public final String displayName;
        public final int minY;
        public final int maxY;
        public final int weight;
        public final int density;
        public final int size;
        public final int primaryId;
        public final String primaryName;
        public final int primaryColor;
        public final int secondaryId;
        public final String secondaryName;
        public final int secondaryColor;
        public final int betweenId;
        public final String betweenName;
        public final int betweenColor;
        public final int sporadicId;
        public final String sporadicName;
        public final int sporadicColor;
        public final String searchIndexLower;

        public VeinDef(String internalName, String displayName, int minY, int maxY, int weight, int density, int size,
                       int primaryId, String primaryName, int primaryColor,
                       int secondaryId, String secondaryName, int secondaryColor,
                       int betweenId, String betweenName, int betweenColor,
                       int sporadicId, String sporadicName, int sporadicColor) {
            this.internalName = internalName != null ? internalName : "";
            this.displayName = displayName != null ? displayName : this.internalName;
            this.minY = minY;
            this.maxY = Math.max(minY + 9, maxY);
            this.weight = weight;
            this.density = Math.max(1, density);
            this.size = Math.max(1, size);
            this.primaryId = primaryId;
            this.primaryName = primaryName != null ? primaryName : "";
            this.primaryColor = primaryColor;
            this.secondaryId = secondaryId;
            this.secondaryName = secondaryName != null ? secondaryName : "";
            this.secondaryColor = secondaryColor;
            this.betweenId = betweenId;
            this.betweenName = betweenName != null ? betweenName : "";
            this.betweenColor = betweenColor;
            this.sporadicId = sporadicId;
            this.sporadicName = sporadicName != null ? sporadicName : "";
            this.sporadicColor = sporadicColor;
            this.searchIndexLower = (this.internalName + " " + this.displayName + " "
                    + this.primaryName + " " + this.secondaryName + " "
                    + this.betweenName + " " + this.sporadicName).toLowerCase();
        }

        public boolean matchesQuery(String queryLower) {
            if (queryLower == null || queryLower.isEmpty()) return true;
            String[] parts = queryLower.trim().split("\\s+");
            for (String p : parts) {
                if (!p.isEmpty() && !searchIndexLower.contains(p)) {
                    return false;
                }
            }
            return true;
        }

        public String summaryOres() {
            StringBuilder sb = new StringBuilder();
            appendOre(sb, primaryName);
            appendOre(sb, secondaryName);
            appendOre(sb, betweenName);
            appendOre(sb, sporadicName);
            return sb.toString();
        }

        private static void appendOre(StringBuilder sb, String name) {
            if (name == null || name.isEmpty()) return;
            if (sb.length() > 0) sb.append(", ");
            sb.append(name);
        }
    }

    /** Exact result of selecting and placing a GTNH ore vein at ore-chunk center (oreseedX, oreseedZ). */
    public static final class VeinRoll {
        public final int oreseedX;
        public final int oreseedZ;
        public final int attempt;
        public final long oreveinSeed;
        public final long placementSeed;
        public final VeinDef vein;
        public final int veinMinY;
        public final int veinWestX;
        public final int veinEastX;
        public final int veinNorthZ;
        public final int veinSouthZ;
        public final long generationSeed;

        public VeinRoll(int oreseedX, int oreseedZ, int attempt, long oreveinSeed, long placementSeed,
                        VeinDef vein, int veinMinY, int veinWestX, int veinEastX,
                        int veinNorthZ, int veinSouthZ, long generationSeed) {
            this.oreseedX = oreseedX;
            this.oreseedZ = oreseedZ;
            this.attempt = attempt;
            this.oreveinSeed = oreveinSeed;
            this.placementSeed = placementSeed;
            this.vein = vein;
            this.veinMinY = veinMinY;
            this.veinWestX = veinWestX;
            this.veinEastX = veinEastX;
            this.veinNorthZ = veinNorthZ;
            this.veinSouthZ = veinSouthZ;
            this.generationSeed = generationSeed;
        }

        public int centerBlockX() {
            return oreseedX * 16 + 8;
        }

        public int centerBlockY() {
            return veinMinY + 3;
        }

        public int centerBlockZ() {
            return oreseedZ * 16 + 8;
        }
    }

    /** Exact predicted ore block inside a chunk. */
    public static final class PredictedOre {
        public final int x;
        public final int y;
        public final int z;
        public final OreRole role;
        public final int materialId;
        public final String materialName;
        public final String veinName;
        public final int colorRgb;

        public PredictedOre(int x, int y, int z, OreRole role, int materialId,
                            String materialName, String veinName, int colorRgb) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.role = role;
            this.materialId = materialId;
            this.materialName = materialName;
            this.veinName = veinName;
            this.colorRgb = colorRgb;
        }

        public long packPos() {
            return packBlockPos(x, y, z);
        }
    }

    /** Packs integer block coordinates into a collision-free 64-bit key (26 bits X, 12 bits Y, 26 bits Z). */
    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) y & 0xFFFL) << 26)
                | ((long) z & 0x3FFFFFFL);
    }

    /** Packs chunk coordinates into a 64-bit key. */
    public static long packChunkPos(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    /** Matches {@code GTWorldgenerator.isOreChunk(int, int)}. */
    public static boolean isOreChunk(int cx, int cz, OregenMode mode) {
        if (mode == OregenMode.EQUAL_SPACING) {
            return Math.floorMod(cx, 3) == 1 && Math.floorMod(cz, 3) == 1;
        }
        return Math.abs(cx) % 3 == 1 && Math.abs(cz) % 3 == 1;
    }

    /** Matches {@code GTWorldgenerator$WorldGenContainer.generateVein} seed formula bit-for-bit. */
    public static long computeOreVeinSeed(long worldSeed, int dimId, int oreseedX, int oreseedZ) {
        return (worldSeed << 16)
                ^ ((((long) dimId & 255L) << 56)
                | (((long) oreseedX & 268435455L) << 28)
                | ((long) oreseedZ & 268435455L));
    }

    /** Returns true if this ore chunk passes the dimension's {@code getOreVeinChance()} roll (default 80%). */
    public static boolean rollChancePasses(long oreveinSeed, int oreVeinChance) {
        PureXstr seedRng = new PureXstr(oreveinSeed);
        return seedRng.nextInt(100) < oreVeinChance;
    }

    /**
     * Rolls vein selection and bounding-box placement for a given {@code attempt} (0-based),
     * matching GT5-Unofficial 5.09.54.265 {@code WorldGenContainer.generateVein} +
     * {@code WorldgenGTOreLayer.resolveVeinPlacement} bit-for-bit.
     */
    public static VeinRoll rollVeinAttempt(long oreveinSeed, int attempt, List<VeinDef> dimVeins,
                                           int totalWeight, int oreseedX, int oreseedZ) {
        if (dimVeins == null || dimVeins.isEmpty() || totalWeight <= 0) {
            return null;
        }
        long h = PureFnv1a64.initialState();
        h = PureFnv1a64.hashStep(h, oreveinSeed);
        h = PureFnv1a64.hashStep(h, attempt);

        PureXstr veinRng = new PureXstr(h);
        VeinDef layer = pickWeightedVein(dimVeins, totalWeight, veinRng);
        if (layer == null) {
            return null;
        }

        long placementSeed = PureFnv1a64.hashStep(h, layer.primaryId);
        veinRng.setSeed(placementSeed);

        int yRange = Math.max(1, layer.maxY - layer.minY - 5);
        int veinMinY = layer.minY + veinRng.nextInt(yRange);
        int oreseedBlockX = oreseedX * 16;
        int oreseedBlockZ = oreseedZ * 16;
        int veinWestX = oreseedBlockX - veinRng.nextInt(layer.size);
        int veinEastX = oreseedBlockX + 16 + veinRng.nextInt(layer.size);
        int veinNorthZ = oreseedBlockZ - veinRng.nextInt(layer.size);
        int veinSouthZ = oreseedBlockZ + 16 + veinRng.nextInt(layer.size);
        long generationSeed = veinRng.getSeed();

        return new VeinRoll(oreseedX, oreseedZ, attempt, oreveinSeed, placementSeed,
                layer, veinMinY, veinWestX, veinEastX, veinNorthZ, veinSouthZ, generationSeed);
    }

    /** Matches {@code WorldgenQuery.findRandomWithWeight(Random)} bit-for-bit. */
    public static VeinDef pickWeightedVein(List<VeinDef> dimVeins, int totalWeight, PureXstr rng) {
        if (totalWeight <= 0 || dimVeins.isEmpty()) return null;
        int r = rng.nextInt(totalWeight);
        for (int i = 0, n = dimVeins.size(); i < n; i++) {
            VeinDef v = dimVeins.get(i);
            r -= v.weight;
            if (r < 0) {
                return v;
            }
        }
        return null;
    }

    /**
     * Replays {@code WorldgenGTOreLayer$LayerGenerator} for a single chunk {@code (chunkX, chunkZ)}
     * against a resolved {@link VeinRoll}, appending every predicted ore block into {@code out}.
     *
     * <p>Because GT5u's {@code LayerGenerator} short-circuits to {@code z++} whenever an RNG check
     * passes regardless of whether the target voxel was stone or cave air, the emitted coordinates
     * are 100% deterministic purely from {@code roll.generationSeed} and chunk offsets!
     */
    public static void simulateVeinInChunk(VeinRoll roll, int chunkX, int chunkZ, List<PredictedOre> out) {
        if (roll == null || roll.vein == null) return;
        int chunkBlockX = chunkX * 16;
        int chunkBlockZ = chunkZ * 16;

        int limitWestX = Math.max(roll.veinWestX, chunkBlockX + 2);
        int limitEastX = Math.min(roll.veinEastX, chunkBlockX + 18);
        if (limitWestX >= limitEastX) return;

        int limitNorthZ = Math.max(roll.veinNorthZ, chunkBlockZ + 2);
        int limitSouthZ = Math.min(roll.veinSouthZ, chunkBlockZ + 18);
        if (limitNorthZ >= limitSouthZ) return;

        double dx = chunkX - roll.oreseedX;
        double dz = chunkZ - roll.oreseedZ;
        int denom = (int) Math.sqrt(2.0 + dx * dx + dz * dz);
        int localDensity = Math.max(1, roll.vein.density / Math.max(1, denom));

        PureXstr rng = new PureXstr(roll.generationSeed);
        VeinDef v = roll.vein;
        int level = roll.veinMinY - 1;

        // Exact 9-layer sequence from WorldgenGTOreLayer.generateWithPlacement (lines 877-921)
        // generateLayer(secondary, between, primary)
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, true, false, false, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, true, false, false, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, true, false, false, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, true, true, false, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, false, true, false, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, false, true, true, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, false, true, true, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level++, false, false, true, out);
        replayLayer(rng, v, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, level, false, false, true, out);
    }

    private static void replayLayer(PureXstr rng, VeinDef v, VeinRoll roll,
                                    int limitWestX, int limitEastX, int limitNorthZ, int limitSouthZ,
                                    int localDensity, int level,
                                    boolean secondary, boolean between, boolean primary,
                                    List<PredictedOre> out) {
        if (level < 1 || level > 254) {
            // Still advance RNG identically even if y is out of bounds!
        }
        for (int x = limitWestX; x < limitEastX; x++) {
            int placeX = Math.max(1, Math.max(Math.abs(roll.veinWestX - x), Math.abs(roll.veinEastX - x)) / localDensity);
            for (int z = limitNorthZ; z < limitSouthZ; z++) {
                int placeZ = Math.max(1, Math.max(Math.abs(roll.veinSouthZ - z), Math.abs(roll.veinNorthZ - z)) / localDensity);

                if (primary && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.primaryId >= 0) {
                    if (level >= 1 && level <= 254) {
                        out.add(new PredictedOre(x, level, z, OreRole.PRIMARY, v.primaryId,
                                v.primaryName, v.internalName, v.primaryColor));
                    }
                    continue;
                }
                if (between && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.betweenId >= 0) {
                    if (level >= 1 && level <= 254) {
                        out.add(new PredictedOre(x, level, z, OreRole.BETWEEN, v.betweenId,
                                v.betweenName, v.internalName, v.betweenColor));
                    }
                    continue;
                }
                if (secondary && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.secondaryId >= 0) {
                    if (level >= 1 && level <= 254) {
                        out.add(new PredictedOre(x, level, z, OreRole.SECONDARY, v.secondaryId,
                                v.secondaryName, v.internalName, v.secondaryColor));
                    }
                    continue;
                }
                if (rng.nextInt(7) == 0 && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.sporadicId >= 0) {
                    if (level >= 1 && level <= 254) {
                        out.add(new PredictedOre(x, level, z, OreRole.SPORADIC, v.sporadicId,
                                v.sporadicName, v.internalName, v.sporadicColor));
                    }
                }
            }
        }
    }

    /**
     * Evaluates all 64 chunks {@code (dx=0..7, dz=0..7)} inside one GTNH 8x8 underground oil region in
     * a single sequential RNG pass, returning packed {@code ((long) bestChunkIdx << 32) | (bestPristine & 0xFFFFFFFFL)}
     * (where {@code dx = bestChunkIdx >> 3, dz = bestChunkIdx & 7}) or {@code -1L} if no chunk exceeds
     * GT5u's 5000-pristine threshold ({@code litersPerCycle > 0}).
     *
     * <p>Bit-for-bit identical to running 64 independent {@code skip}-based predictions because
     * {@link PureXstr#nextFloat()} advances {@code next(24)} exactly once per chunk.</p>
     */
    public static long findRichestOilChunkInRegion(PureXstr rngAfterBaseAmount, int baseAmount) {
        if (rngAfterBaseAmount == null || baseAmount <= 0) return -1L;
        int bestIdx = -1;
        int bestPristine = 0;
        for (int idx = 0; idx < 64; idx++) {
            int pristine = (int) ((float) baseAmount * (0.75F + rngAfterBaseAmount.nextFloat() / 2.0F));
            if (pristine > 5000 && (bestIdx < 0 || pristine > bestPristine)) {
                bestIdx = idx;
                bestPristine = pristine;
            }
        }
        if (bestIdx < 0) return -1L;
        return (((long) bestIdx) << 32) | (bestPristine & 0xFFFFFFFFL);
    }
}
