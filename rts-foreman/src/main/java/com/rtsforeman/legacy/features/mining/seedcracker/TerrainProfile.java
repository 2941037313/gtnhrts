package com.rtsforeman.legacy.features.mining.seedcracker;

import java.util.Locale;

/**
 * 主世界类型取自当前连接，群系证据取自已收到的区块。RWG2 两种模式共用群系，
 * 只有世界类型能区分是否开启大陆。区块只用于核对生成器所属的系列。
 */
public record TerrainProfile(Mode declared, Family manager, int rwgChunks, int rwg2Chunks) {
    public enum Family { UNKNOWN, VANILLA, RWG, RWG2 }

    public enum Mode {
        UNKNOWN(Family.UNKNOWN), OTHER(Family.UNKNOWN), VANILLA(Family.VANILLA),
        RWG(Family.RWG), RWG2(Family.RWG2), RWG2_CONTINENTS(Family.RWG2);

        final Family family;

        Mode(Family family) {
            this.family = family;
        }

        static Mode from(String type) {
            if (type == null || type.isBlank()) return UNKNOWN;
            return switch (type.trim().toUpperCase(Locale.ROOT)) {
                case "RWG" -> RWG;
                case "RWG2" -> RWG2;
                case "RWG2_CONTINENTS" -> RWG2_CONTINENTS;
                case "DEFAULT", "DEFAULT_1_1", "LARGEBIOMES", "AMPLIFIED" -> VANILLA;
                default -> OTHER;
            };
        }
    }

    static final TerrainProfile EMPTY = new TerrainProfile(Mode.UNKNOWN, Family.UNKNOWN, 0, 0);

    static Family managerFamily(String className) {
        return switch (className) {
            case "rwg.world.ChunkManagerRealistic" -> Family.RWG;
            case "rwg2.world.ChunkManagerRealistic" -> Family.RWG2;
            case "net.minecraft.world.biome.WorldChunkManager" -> Family.VANILLA;
            default -> Family.UNKNOWN;
        };
    }

    static Family biomeFamily(String className) {
        // BOP 群系可由两代 RWG 共同使用。群系名和可配置的数字 ID 都不是可靠的标志。
        if (className.startsWith("rwg.biomes.")) return Family.RWG;
        if (className.startsWith("rwg2.biomes.")) return Family.RWG2;
        return Family.UNKNOWN;
    }

    public Family observed() {
        if (rwgChunks > 0 && rwg2Chunks == 0) return Family.RWG;
        if (rwg2Chunks > 0 && rwgChunks == 0) return Family.RWG2;
        return Family.UNKNOWN;
    }

    public boolean conflict() {
        if (rwgChunks > 0 && rwg2Chunks > 0) return true;
        return contradicts(declared.family, manager) || contradicts(declared.family, observed())
                || contradicts(manager, observed());
    }

    private static boolean contradicts(Family a, Family b) {
        return a != Family.UNKNOWN && b != Family.UNKNOWN && a != b;
    }

    public boolean confirmedRwgFamily() {
        return !conflict() && observed() != Family.UNKNOWN && rwgChunks + rwg2Chunks >= 2
                && (observed() == declared.family || observed() == manager);
    }

    public boolean allowsVanillaCheck() {
        return declared == Mode.VANILLA && manager == Family.VANILLA && !conflict();
    }

    /** 补充同类群系样本不会中断正在运行的任务。 */
    public boolean compatibleWith(TerrainProfile initial) {
        return !conflict() && !initial.conflict() && declared == initial.declared && manager == initial.manager
                && !contradicts(initial.observed(), observed());
    }
}
