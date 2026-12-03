package com.gtnhrts.oresim.seedcracker;

import java.util.Objects;

/**
 * Immutable world-feature observations collected client-side for 1.7.10 GTNH seed cracking.
 */
public final class SeedObservations {
    private SeedObservations() {}

    /** Vanilla 1.7.10 region structures with exact MapGen salts and 32-chunk region grid. */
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

    /** Detected 1.7.10 structure chunk coordinates (maps directly to LCG region offset). */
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
     * Detected GTNH ore vein at an ore chunk center.
     *
     * <p>Because GTNH's {@code oreveinSeed = (worldSeed << 16) ^ ...} depends strictly on the
     * lower 48 bits of {@code worldSeed}, every observed GTNH ore vein directly constrains {@code S48}!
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

    /** Sampled 1.7.10 biome point used during upper-16-bit lifting (S48 -> 64-bit world seed). */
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

    /** Detected 1.7.10 Mob Spawner dungeon floor observation. */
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
