package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.client.RtsI18n;

import java.util.Locale;
import java.util.Objects;

/**
 * 客户端本地采集的不可变世界特征观测数据结构，用于 1.7.10 GTNH 种子反推。
 *
 * <p>原生优先支持 GTNH 专属世界生成结构（{@code VillageNames} 现代村庄 / 雪屋 / 海底神殿、
 * {@code LootGames} 地下解谜地牢、{@code AE2} 陨石天石箱、{@code Witchery} 柳条人）与 GTNH 大型矿脉，
 * 无需依赖原版神殿即可在 RWG / BOP / 默认世界类型下完成纯客户端种子反推。
 */
public final class SeedObservations {
    /** GTNH {@code VillageNames} 22 种城镇中心与水井欢迎木牌的标准英文标题前缀集合（小写匹配）。 */
    private static final String[] VN_TOWN_SIGN_PREFIXES = {
            "welcome to",
            "village of",
            "village:",
            "town of",
            "town:",
            "villa at",
            "city of",
            "city:",
            "hamlet of",
            "hamlet:",
            "outpost of",
            "outpost:"
    };

    private SeedObservations() {}

    /** 主世界 BuildCraft 天然石油喷口的中心方块。Y 只用于展示，不代表地下油田。 */
    public record OilSpringObs(int x, int y, int z, boolean large) {}

    /**
     * 纯无头可测的 GTNH {@code VillageNames} 城镇中心命名木牌文本判定器。
     *
     * <p>全部 22 种 {@code StartVN} 城镇中心以及水井装饰的木牌均以固定欢迎前缀开头，
     * 并在后续行记录非空村庄名称（自动排除仅写有 "Market" 的普通集市摊位）。
     */
    public static boolean isVillageNamesTownSignText(String[] signText) {
        if (signText == null || signText.length == 0) return false;
        int headerIdx = -1;
        for (int i = 0; i < Math.min(2, signText.length); i++) {
            String line = stripMcFormatting(signText[i]).trim().toLowerCase(Locale.ROOT);
            if (line.isEmpty()) continue;
            for (String prefix : VN_TOWN_SIGN_PREFIXES) {
                if (line.equals(prefix) || line.startsWith(prefix + " ")) {
                    headerIdx = i;
                    break;
                }
            }
            if (headerIdx >= 0) break;
        }
        if (headerIdx < 0) return false;

        for (int i = headerIdx + 1; i < signText.length; i++) {
            String nameLine = stripMcFormatting(signText[i]).trim();
            if (nameLine.length() >= 2 && !nameLine.equalsIgnoreCase("market")) {
                return true;
            }
        }
        return false;
    }

    /** 剥离木牌文本中的 Minecraft {@code §x} 颜色与样式格式符。 */
    private static String stripMcFormatting(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c == '\u00A7' && i + 1 < n) {
                i++;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 结构随机生成器的底层数学模型类别。 */
    public enum GeneratorKind {
        /** {@code World.setRandomSeed(rx, rz, salt)} + 两次均匀 {@code nextInt(offsetRange)}。 */
        MAPGEN_UNIFORM,
        /** {@code World.setRandomSeed(rx, rz, salt)} + 两次三角分布 {@code (nextInt(b)+nextInt(b))/2}。 */
        MAPGEN_TRIANGULAR,
        /** GTNH {@code LootGamesWorldGen.canSpawnInChunk_v3} 菱形晶格 LCG 模型。 */
        LOOTGAMES_RHOMBUS,
        /** GTNH {@code AE2 MeteoriteWorldGen} + {@code Platform.seedFromGrid} 精确天石箱方块坐标模型。 */
        AE2_METEORITE_GRID
    }

    /** 带有精确随机盐值与网格参数的 GTNH 及 1.7.10 区域结构类型（GTNH 原生结构优先排列）。 */
    public enum StructureType {
        /** GTNH {@code VillageNames MapGenVillageVN} 50 区块现代村庄网格（{@code offsetRange=20}）。 */
        GTNH_VILLAGE("GTNH Village", "gui.gtnhrts.oresim.struct.gtnh_village",
                GeneratorKind.MAPGEN_UNIFORM, 10387312L, 50, 20, 8.643856),
        /** GTNH {@code LootGames} 地下解谜地牢菱形网格（{@code rhombus=20, bound=37}）。 */
        LOOTGAMES_DUNGEON("LootGames Dungeon", "gui.gtnhrts.oresim.struct.lootgames_dungeon",
                GeneratorKind.LOOTGAMES_RHOMBUS, 0L, 20, 37, 8.833902),
        /** GTNH {@code AE2 MeteoriteWorldGen} 707 格方块级天石箱陨石网格（{@code bound=567}，单颗贡献 18.3 bits）。 */
        AE2_METEORITE("AE2 Meteorite", "gui.gtnhrts.oresim.struct.ae2_meteorite",
                GeneratorKind.AE2_METEORITE_GRID, 0L, 707, 567, 18.294373),
        /** GTNH {@code VillageNames VNMapGenIgloo} 32 区块雪屋网格（{@code offsetRange=24}）。 */
        GTNH_IGLOO("GTNH Igloo", "gui.gtnhrts.oresim.struct.gtnh_igloo",
                GeneratorKind.MAPGEN_UNIFORM, 14357617L, 32, 24, 9.169925),
        /** GTNH {@code Witchery} 20 区块高频柳条人干草巨像网格（{@code offsetRange=12}）。 */
        WITCHERY_WICKER_MAN("Witchery Wicker Man", "gui.gtnhrts.oresim.struct.witchery_wickerman",
                GeneratorKind.MAPGEN_UNIFORM, 10387312L, 20, 12, 7.169925),
        /** GTNH {@code VillageNames StructureOceanMonument} 32 区块三角分布海底神殿网格（{@code offsetRange=27}）。 */
        GTNH_OCEAN_MONUMENT("GTNH Ocean Monument", "gui.gtnhrts.oresim.struct.gtnh_monument",
                GeneratorKind.MAPGEN_TRIANGULAR, 10387313L, 32, 27, 8.900000),
        DESERT_PYRAMID("Desert Pyramid", "gui.gtnhrts.oresim.struct.desert_pyramid",
                GeneratorKind.MAPGEN_UNIFORM, 14357617L, 32, 24, 9.169925),
        JUNGLE_TEMPLE("Jungle Temple", "gui.gtnhrts.oresim.struct.jungle_temple",
                GeneratorKind.MAPGEN_UNIFORM, 14357617L, 32, 24, 9.169925),
        WITCH_HUT("Witch Hut", "gui.gtnhrts.oresim.struct.witch_hut",
                GeneratorKind.MAPGEN_UNIFORM, 14357617L, 32, 24, 9.169925),
        VILLAGE("Vanilla Village (32ch)", "gui.gtnhrts.oresim.struct.village",
                GeneratorKind.MAPGEN_UNIFORM, 10387312L, 32, 24, 9.169925);

        public final String label;
        private final String langKey;
        public final GeneratorKind kind;
        public final long salt;
        public final int spacing;
        public final int offsetRange;
        public final double defaultEntropyBits;

        StructureType(String label, String langKey, GeneratorKind kind,
                      long salt, int spacing, int offsetRange, double defaultEntropyBits) {
            this.label = label;
            this.langKey = langKey;
            this.kind = kind;
            this.salt = salt;
            this.spacing = spacing;
            this.offsetRange = offsetRange;
            this.defaultEntropyBits = defaultEntropyBits;
        }

        public String displayLabel() {
            return RtsI18n.tr(langKey, label);
        }
    }

    /** 已检测到的 GTNH / 1.7.10 结构观测记录（支持动态整合包网格参数与方块级精确坐标）。 */
    public static final class StructureObs {
        public final StructureType type;
        public final int chunkX;
        public final int chunkZ;
        public final int spacing;
        public final int offsetRange;
        public final int regionX;
        public final int regionZ;
        public final int offsetX;
        public final int offsetZ;
        /** 是否附带精确方块坐标（例如 AE2 陨石中心天石箱 {@code (metX, metZ)}）。 */
        public final boolean hasExactBlockPos;
        public final int blockX;
        public final int blockZ;

        public StructureObs(StructureType type, int chunkX, int chunkZ) {
            this(type, chunkX, chunkZ, type.spacing, type.offsetRange, false, chunkX * 16 + 8, chunkZ * 16 + 8);
        }

        public StructureObs(StructureType type, int chunkX, int chunkZ, int customSpacing, int customOffsetRange) {
            this(type, chunkX, chunkZ, customSpacing, customOffsetRange, false, chunkX * 16 + 8, chunkZ * 16 + 8);
        }

        private StructureObs(StructureType type, int chunkX, int chunkZ,
                             int spacing, int offsetRange,
                             boolean hasExactBlockPos, int blockX, int blockZ) {
            this.type = Objects.requireNonNull(type);
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.spacing = Math.max(1, spacing);
            this.offsetRange = Math.max(1, offsetRange);
            this.hasExactBlockPos = hasExactBlockPos;
            this.blockX = blockX;
            this.blockZ = blockZ;

            if (type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
                int span = this.spacing * 2;
                int u = chunkX * 2 + chunkZ;
                int v = chunkZ * 2 + chunkX;
                // LootGamesWorldGen.canSpawnInChunk_v3 使用 Java 截断整除 `/` 与正余数 mod
                this.regionX = u / span;
                this.regionZ = v / span;
                int modU = u % span;
                if (modU < 0) modU += span;
                int modV = v % span;
                if (modV < 0) modV += span;
                this.offsetX = modU;
                this.offsetZ = modV;
            } else if (type.kind == GeneratorKind.AE2_METEORITE_GRID) {
                // AE2 陨石按方块级网格边长 gridSize（默认 707 格）执行向下取整 floorDiv 划分网格单元
                int gridSize = this.spacing;
                this.regionX = Math.floorDiv(chunkX << 4, gridSize);
                this.regionZ = Math.floorDiv(chunkZ << 4, gridSize);
                int baseBlockX = hasExactBlockPos ? blockX : (chunkX * 16 + 8);
                int baseBlockZ = hasExactBlockPos ? blockZ : (chunkZ * 16 + 8);
                this.offsetX = baseBlockX - this.regionX * gridSize;
                this.offsetZ = baseBlockZ - this.regionZ * gridSize;
            } else {
                // 标准 MapGen 区块网格结构按区块步长 spacing 执行 floorDiv 分解区域坐标与正偏移量
                this.regionX = Math.floorDiv(chunkX, this.spacing);
                this.regionZ = Math.floorDiv(chunkZ, this.spacing);
                this.offsetX = chunkX - this.regionX * this.spacing;
                this.offsetZ = chunkZ - this.regionZ * this.spacing;
            }
        }

        /** 构造带有天石箱精确方块坐标 {@code (skyChestX, skyChestZ)} 的 AE2 陨石观测。 */
        public static StructureObs ae2MeteoriteBlock(int skyChestX, int skyChestZ, int minMeteoriteDistance) {
            int gridSize = Math.max(80, minMeteoriteDistance);
            int margin = Math.max(1, gridSize / 10);
            int bound = Math.max(1, gridSize - 2 * margin);
            return new StructureObs(StructureType.AE2_METEORITE, skyChestX >> 4, skyChestZ >> 4,
                    gridSize, bound, true, skyChestX, skyChestZ);
        }

        /** 校验当前观测点的区域内偏移量是否落在该结构生成器数学上可能生成的合法边界区间内。 */
        public boolean isValidRegionOffset() {
            if (type.kind == GeneratorKind.LOOTGAMES_RHOMBUS) {
                // LootGames 菱形晶格固定带 +3 起始安全边距，合法余数区间为 [3 .. 2*spacing - 1]
                int span = spacing * 2;
                return offsetX >= 3 && offsetX < span && offsetZ >= 3 && offsetZ < span;
            }
            if (type.kind == GeneratorKind.AE2_METEORITE_GRID) {
                // AE2 陨石距网格四边各保留 gridSize/10 边距，精确天石箱须落在 [margin .. margin + offsetRange) 内；
                // 手动按区块录入时只需该 16x16 区块包围盒与合法生成区存在交集即可
                int margin = Math.max(1, spacing / 10);
                if (hasExactBlockPos) {
                    return offsetX >= margin && offsetX < margin + offsetRange
                            && offsetZ >= margin && offsetZ < margin + offsetRange;
                }
                int minX = (chunkX << 4) - regionX * spacing;
                int maxX = minX + 15;
                int minZ = (chunkZ << 4) - regionZ * spacing;
                int maxZ = minZ + 15;
                return maxX >= margin && minX < margin + offsetRange
                        && maxZ >= margin && minZ < margin + offsetRange;
            }
            return offsetX >= 0 && offsetX < offsetRange
                    && offsetZ >= 0 && offsetZ < offsetRange;
        }

        /** 该结构是否支持低 20 位同余筛或超高步长 CRT 状态步进。 */
        public boolean isLowBitAnchor() {
            if (type.kind == GeneratorKind.MAPGEN_UNIFORM && ((offsetRange & 1) == 0)) {
                return true;
            }
            // 原点 (0,0) 网格内具备天石箱精确方块坐标的 AE2 陨石支持 3 步合并逆元 CRT 步进（lcm=4536），同样可作独立锚点
            return type.kind == GeneratorKind.AE2_METEORITE_GRID
                    && hasExactBlockPos && regionX == 0 && regionZ == 0
                    && offsetRange > 1 && ((offsetRange & 1) == 1);
        }

        /** 返回单次均匀 {@code nextInt(offsetRange)} 可无损下沉至低 20 位的 2 的幂模数（如 24->8, 20->4, 12->4）。 */
        public int lowBitModulus() {
            if (type.kind != GeneratorKind.MAPGEN_UNIFORM) return 1;
            return Math.min(8, Integer.lowestOneBit(offsetRange));
        }

        /** 计算该条结构观测对 48 位结构种子空间提供的理论信息熵比特数（{@code log2} 状态压缩比）。 */
        public double entropyBits() {
            if (type.kind == GeneratorKind.AE2_METEORITE_GRID) {
                if (hasExactBlockPos) {
                    return Math.log((double) offsetRange * (double) offsetRange) / Math.log(2.0);
                }
                double cells = Math.max(1.0, (offsetRange / 16.0) * (offsetRange / 16.0));
                return Math.log(cells) / Math.log(2.0);
            }
            if (type.kind == GeneratorKind.MAPGEN_UNIFORM && offsetRange != type.offsetRange) {
                return Math.log((double) offsetRange * (double) offsetRange) / Math.log(2.0);
            }
            return type.defaultEntropyBits;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof StructureObs)) return false;
            StructureObs that = (StructureObs) o;
            return chunkX == that.chunkX && chunkZ == that.chunkZ && type == that.type;
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, chunkX, chunkZ);
        }

        @Override
        public String toString() {
            // 具备精确天石箱方块坐标的 AE2 陨石优先输出方块级与区块级双坐标，便于调试核验
            if (type.kind == GeneratorKind.AE2_METEORITE_GRID && hasExactBlockPos) {
                return type.label + " @block(" + blockX + "," + blockZ + ") chunk(" + chunkX + "," + chunkZ + ")";
            }
            return type.label + " @chunk(" + chunkX + "," + chunkZ + ") reg(" + regionX + "," + regionZ
                    + ") off(" + offsetX + "," + offsetZ + ")";
        }
    }

    /**
     * 在矿脉区块中心检测到的真实 GTNH 矿脉观测记录。
     *
     * <p>由于 GTNH 的 {@code oreveinSeed = (worldSeed << 16) ^ ...} 严格仅依赖 {@code worldSeed} 的低 48 位，
     * 因此每一处观测到的 GTNH 矿脉都能直接强力约束 {@code S48}！
     */
    public static final class GtnhVeinObs {
        public final int dimId;
        public final String dimName;
        public final int oreseedX;
        public final int oreseedZ;
        public final String veinInternalName;
        public final int observedMinY;
        public final int observedMaxY;
        public final int matchedOreBlocks;

        public GtnhVeinObs(int dimId, String dimName, int oreseedX, int oreseedZ,
                           String veinInternalName, int observedMinY, int observedMaxY, int matchedOreBlocks) {
            this.dimId = dimId;
            this.dimName = dimName != null ? dimName : "Overworld";
            this.oreseedX = oreseedX;
            this.oreseedZ = oreseedZ;
            this.veinInternalName = veinInternalName != null ? veinInternalName : "";
            this.observedMinY = observedMinY;
            this.observedMaxY = observedMaxY;
            this.matchedOreBlocks = matchedOreBlocks;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof GtnhVeinObs)) return false;
            GtnhVeinObs that = (GtnhVeinObs) o;
            return dimId == that.dimId && oreseedX == that.oreseedX && oreseedZ == that.oreseedZ;
        }

        @Override
        public int hashCode() {
            return Objects.hash(dimId, oreseedX, oreseedZ);
        }

        @Override
        public String toString() {
            return veinInternalName + " @oreChunk(" + oreseedX + "," + oreseedZ + ") Y="
                    + observedMinY + ".." + observedMaxY + " (" + matchedOreBlocks + " blocks)";
        }
    }

    /** 用于高 16 位种子提升（S48 -> 64 位世界种子）的 1.7.10 生物群系采样点。 */
    public static final class BiomeObs {
        public final int blockX;
        public final int blockZ;
        public final int biomeId;

        public BiomeObs(int blockX, int blockZ, int biomeId) {
            this.blockX = blockX;
            this.blockZ = blockZ;
            this.biomeId = biomeId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof BiomeObs)) return false;
            BiomeObs biomeObs = (BiomeObs) o;
            return blockX == biomeObs.blockX && blockZ == biomeObs.blockZ;
        }

        @Override
        public int hashCode() {
            return Objects.hash(blockX, blockZ);
        }
    }

    /** 检测到的 1.7.10 刷怪笼地牢地板观测数据。 */
    public static final class DungeonObs {
        public final int x;
        public final int y;
        public final int z;
        public final int cobbleCount;
        public final int mossyCount;

        public DungeonObs(int x, int y, int z, int cobbleCount, int mossyCount) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.cobbleCount = cobbleCount;
            this.mossyCount = mossyCount;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DungeonObs)) return false;
            DungeonObs that = (DungeonObs) o;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            return Objects.hash(x, y, z);
        }
    }
}
