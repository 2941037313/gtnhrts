package com.gtnhrts.oresim.seedcracker;

import java.util.Objects;

/**
 * 客户端本地采集的不可变世界特征观测数据结构，用于 1.7.10 GTNH 种子反推。
 */
public final class SeedObservations {
    private SeedObservations() {}

    /** 带有精确 MapGen 随机盐值与 32 区块网格参数的原版 1.7.10 区域结构类型。 */
    public enum StructureType {
        DESERT_PYRAMID("Desert Pyramid", "gui.gtnhrts.oresim.struct.desert_pyramid", 14357617L, 32, 24),
        JUNGLE_TEMPLE("Jungle Temple", "gui.gtnhrts.oresim.struct.jungle_temple", 14357617L, 32, 24),
        WITCH_HUT("Witch Hut", "gui.gtnhrts.oresim.struct.witch_hut", 14357617L, 32, 24),
        VILLAGE("Village", "gui.gtnhrts.oresim.struct.village", 10387312L, 32, 24);

        public final String label;
        private final String langKey;
        public final long salt;
        public final int spacing;
        public final int offsetRange;

        StructureType(String label, String langKey, long salt, int spacing, int offsetRange) {
            this.label = label;
            this.langKey = langKey;
            this.salt = salt;
            this.spacing = spacing;
            this.offsetRange = offsetRange;
        }

        public String displayLabel() {
            return com.gtnhrts.client.RtsI18n.tr(langKey, label);
        }
    }

    /** 已检测到的 1.7.10 遗迹结构区块坐标（直接对应 LCG 区域内偏移量）。 */
    public static final class StructureObs {
        public final StructureType type;
        public final int chunkX;
        public final int chunkZ;
        public final int regionX;
        public final int regionZ;
        public final int offsetX;
        public final int offsetZ;

        public StructureObs(StructureType type, int chunkX, int chunkZ) {
            this.type = Objects.requireNonNull(type);
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.regionX = Math.floorDiv(chunkX, type.spacing);
            this.regionZ = Math.floorDiv(chunkZ, type.spacing);
            this.offsetX = chunkX - this.regionX * type.spacing;
            this.offsetZ = chunkZ - this.regionZ * type.spacing;
        }

        public boolean isValidRegionOffset() {
            return offsetX >= 0 && offsetX < type.offsetRange
                    && offsetZ >= 0 && offsetZ < type.offsetRange;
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
