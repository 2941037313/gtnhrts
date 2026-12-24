package com.gtnhrts.features.mining.math;

import java.util.List;

/**
 * GTNH 2.9.0 / GT5-Unofficial 5.09.54.265 矿脉生成数学逻辑的纯无头（Headless）实现。
 *
 * <p>零 Minecraft 或 GregTech 运行时类导入——在实时 GTNH 2.9.0 客户端、独立 JUnit 5 单元测试
 * 以及 SeedCracker 多线程工作池中执行结果完全一致。
 */
public final class GtnhOreSimMath {
    private GtnhOreSimMath() {}

    public enum OregenMode {
        EQUAL_SPACING,
        AXIS_SYMMETRICAL
    }

    /** 两种规则共用矿种抽取。放矿种子决定高度、边界和后续每块矿石的位置。 */
    public enum PlacementRule {
        CURRENT, LEGACY_XOR;

        public long seed(long oreveinSeed, long attemptHash, int primaryId) {
            return this == LEGACY_XOR ? oreveinSeed ^ primaryId : PureFnv1a64.hashStep(attemptHash, primaryId);
        }
    }

    public enum OreRole {
        PRIMARY,
        SECONDARY,
        BETWEEN,
        SPORADIC
    }

    /** 从 {@code WorldgenGTOreLayer} 提取出的特定维度不可变矿脉定义。 */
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

    /** 在矿脉区块中心 (oreseedX, oreseedZ) 抽取并放置 GTNH 矿脉的精确计算结果。 */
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

    /** 区块内单个预测矿石方块的精确数据。 */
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

    /** 将整数方块坐标打包为无碰撞的 64 位键值（X 占 26 位，Y 占 12 位，Z 占 26 位）。 */
    public static long packBlockPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) y & 0xFFFL) << 26)
                | ((long) z & 0x3FFFFFFL);
    }

    /** 将区块坐标打包为 64 位键值。 */
    public static long packChunkPos(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    /** 与 {@code GTWorldgenerator.isOreChunk(int, int)} 判定逻辑一致。 */
    public static boolean isOreChunk(int cx, int cz, OregenMode mode) {
        if (mode == OregenMode.EQUAL_SPACING) {
            return Math.floorMod(cx, 3) == 1 && Math.floorMod(cz, 3) == 1;
        }
        return Math.abs(cx) % 3 == 1 && Math.abs(cz) % 3 == 1;
    }

    /** 与 {@code GTWorldgenerator$WorldGenContainer.generateVein} 的种子公式逐位一致。 */
    public static long computeOreVeinSeed(long worldSeed, int dimId, int oreseedX, int oreseedZ) {
        return (worldSeed << 16)
                ^ ((((long) dimId & 255L) << 56)
                | (((long) oreseedX & 268435455L) << 28)
                | ((long) oreseedZ & 268435455L));
    }

    /** 若该矿脉区块通过当前维度的 {@code getOreVeinChance()} 生成概率检定（默认 80%），则返回 true。 */
    public static boolean rollChancePasses(long oreveinSeed, int oreVeinChance) {
        PureXstr seedRng = new PureXstr(oreveinSeed);
        return seedRng.nextInt(100) < oreVeinChance;
    }

    /**
     * 对给定的第 {@code attempt} 次尝试（从 0 开始）执行矿脉抽取与包围盒放置推演，
     * 与 GT5-Unofficial 5.09.54.265 的 {@code WorldGenContainer.generateVein} +
     * {@code WorldgenGTOreLayer.resolveVeinPlacement} 逐位精确一致。
     */
    public static VeinRoll rollVeinAttempt(long oreveinSeed, int attempt, List<VeinDef> dimVeins,
                                           int totalWeight, int oreseedX, int oreseedZ) {
        return rollVeinAttempt(oreveinSeed, attempt, dimVeins, totalWeight, oreseedX, oreseedZ, PlacementRule.CURRENT);
    }

    public static VeinRoll rollVeinAttempt(long oreveinSeed, int attempt, List<VeinDef> dimVeins,
                                          int totalWeight, int oreseedX, int oreseedZ, PlacementRule rule) {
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

        long placementSeed = rule.seed(oreveinSeed, h, layer.primaryId);
        return place(oreveinSeed, attempt, oreseedX, oreseedZ, layer, placementSeed, veinRng);
    }

    /** 后台首抽快照可以跨规则复用矿种，但不能复用放矿坐标。 */
    public static VeinRoll withPlacement(VeinRoll roll, PlacementRule rule) {
        long h = PureFnv1a64.hashStep(PureFnv1a64.hashStep(PureFnv1a64.initialState(), roll.oreveinSeed), roll.attempt);
        long seed = rule.seed(roll.oreveinSeed, h, roll.vein.primaryId);
        if (seed == roll.placementSeed) return roll;
        return place(roll.oreveinSeed, roll.attempt, roll.oreseedX, roll.oreseedZ, roll.vein, seed, new PureXstr(seed));
    }

    private static VeinRoll place(long oreveinSeed, int attempt, int oreseedX, int oreseedZ, VeinDef layer,
                                  long placementSeed, PureXstr veinRng) {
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

    /** 与 {@code WorldgenQuery.findRandomWithWeight(Random)} 加权随机抽取逐位一致。 */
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

    /** 预测所有矿石和检查单个放矿位置共用同一条随机数序列。 */
    public static void simulateVeinInChunk(VeinRoll roll, int chunkX, int chunkZ, List<PredictedOre> out) {
        anyOreInChunk(roll, chunkX, chunkZ, (x, y, z, role) -> {
            VeinDef v = roll.vein;
            out.add(switch (role) {
                case PRIMARY -> new PredictedOre(x, y, z, role, v.primaryId, v.primaryName, v.internalName, v.primaryColor);
                case SECONDARY -> new PredictedOre(x, y, z, role, v.secondaryId, v.secondaryName, v.internalName, v.secondaryColor);
                case BETWEEN -> new PredictedOre(x, y, z, role, v.betweenId, v.betweenName, v.internalName, v.betweenColor);
                case SPORADIC -> new PredictedOre(x, y, z, role, v.sporadicId, v.sporadicName, v.internalName, v.sporadicColor);
            });
            return false;
        });
    }

    @FunctionalInterface
    public interface OrePositionTest {
        boolean test(int x, int y, int z, OreRole role);
    }

    /** 依次检查 GT 实际尝试放矿的坐标。地形预检命中即可退出，无需分配整层方块列表。 */
    public static boolean anyOreInChunk(VeinRoll roll, int chunkX, int chunkZ, OrePositionTest test) {
        if (roll == null || roll.vein == null) return false;
        int chunkBlockX = chunkX * 16;
        int chunkBlockZ = chunkZ * 16;

        int limitWestX = Math.max(roll.veinWestX, chunkBlockX + 2);
        int limitEastX = Math.min(roll.veinEastX, chunkBlockX + 18);
        if (limitWestX >= limitEastX) return false;

        int limitNorthZ = Math.max(roll.veinNorthZ, chunkBlockZ + 2);
        int limitSouthZ = Math.min(roll.veinSouthZ, chunkBlockZ + 18);
        if (limitNorthZ >= limitSouthZ) return false;

        double dx = chunkX - roll.oreseedX;
        double dz = chunkZ - roll.oreseedZ;
        int denom = (int) Math.sqrt(2.0 + dx * dx + dz * dz);
        int localDensity = Math.max(1, roll.vein.density / Math.max(1, denom));

        PureXstr rng = new PureXstr(roll.generationSeed);
        // GT 从下往上生成九层。副矿在 0..3 层，夹层矿在 3..6 层，主矿在 5..8 层。
        for (int layer = 0; layer < 9; layer++) {
            if (replayLayer(rng, roll, limitWestX, limitEastX, limitNorthZ, limitSouthZ, localDensity, layer, test)) {
                return true;
            }
        }
        return false;
    }

    private static boolean replayLayer(PureXstr rng, VeinRoll roll, int limitWestX, int limitEastX,
                                       int limitNorthZ, int limitSouthZ, int localDensity,
                                       int layer, OrePositionTest test) {
        VeinDef v = roll.vein;
        int level = roll.veinMinY - 1 + layer;
        boolean secondary = layer <= 3;
        boolean between = layer >= 3 && layer <= 6;
        boolean primary = layer >= 5;
        for (int x = limitWestX; x < limitEastX; x++) {
            int placeX = Math.max(1, Math.max(Math.abs(roll.veinWestX - x), Math.abs(roll.veinEastX - x)) / localDensity);
            for (int z = limitNorthZ; z < limitSouthZ; z++) {
                int placeZ = Math.max(1, Math.max(Math.abs(roll.veinSouthZ - z), Math.abs(roll.veinNorthZ - z)) / localDensity);

                // 保留 GT 的短路次序。越界的层仍要推进随机数，否则后续矿石位置都会偏移。
                OreRole role;
                if (primary && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.primaryId >= 0) {
                    role = OreRole.PRIMARY;
                } else if (between && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.betweenId >= 0) {
                    role = OreRole.BETWEEN;
                } else if (secondary && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.secondaryId >= 0) {
                    role = OreRole.SECONDARY;
                } else if (rng.nextInt(7) == 0 && (rng.nextInt(placeZ) == 0 || rng.nextInt(placeX) == 0) && v.sporadicId >= 0) {
                    role = OreRole.SPORADIC;
                } else {
                    continue;
                }
                if (level >= 1 && level <= 254 && test.test(x, level, z, role)) return true;
            }
        }
        return false;
    }

    /**
     * 在单次顺序随机数遍历中评估一个 GTNH 8x8 地下石油区域内的全部 64 个区块 {@code (dx=0..7, dz=0..7)}，
     * 返回打包后的峰值结果 {@code ((long) bestChunkIdx << 32) | (bestPristine & 0xFFFFFFFFL)}
     * （其中 {@code dx = bestChunkIdx >> 3, dz = bestChunkIdx & 7}）；若无任何区块超过 GT5U 的
     * 5000 原始储量阈值（{@code litersPerCycle > 0}），则返回 {@code -1L}。
     *
     * <p>由于 {@link PureXstr#nextFloat()} 在每个区块恰好调用一次 {@code next(24)}，因此与运行 64 次独立的
     * {@code skip} 预测逐位完全等价。</p>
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
