package com.gtnhrts.rts.core.migrate;

import java.nio.file.Path;
import java.util.List;

/** Legacy path constants only; never reads, guesses scope, or migrates business fields. */
public final class LegacyPaths {
    public static final String CONFIG_DIR = "config/gtnhrts";
    public static final String QUEUES = CONFIG_DIR + "/queues";
    public static final String SUCCESS_ROUTES = CONFIG_DIR + "/successful_routes";
    public static final String STORAGE_FILTER = CONFIG_DIR + "/storage_filter";
    public static final String STORAGE_CACHE = CONFIG_DIR + "/storage_cache";
    public static final String PRODUCTION_LINES = CONFIG_DIR + "/production_lines";
    public static final String CROPS_ZONES = CONFIG_DIR + "/crops_zones";
    public static final String RECOVERY = CONFIG_DIR + "/recovery";
    public static final String LP_ORDERS = CONFIG_DIR + "/lp_orders";
    public static final String ORE_SIM_SEEDS = CONFIG_DIR + "/oresim_seeds.properties";
    public static final String BLUEPRINTS = "rtsbuilding-blueprints";
    public static final String BUILTIN_CONFIG = "config/rts_building";
    public static final String LOGS = "logs/gtnhrts";
    private LegacyPaths() {}
    public static List<Path> dataRoots(Path gameDir) {
        if (gameDir == null) throw new NullPointerException("gameDir");
        return List.of(gameDir.resolve("config").resolve("gtnhrts"), gameDir.resolve(BLUEPRINTS),
                gameDir.resolve("config").resolve("rts_building"));
    }
    /** Logs are diagnostics only, never player data. */
    public static boolean isDiagnosticLogOnly(Path path) {
        if (path == null) return false;
        String normalized = path.normalize().toString().replace('\\', '/');
        return normalized.contains("logs/gtnhrts/") || normalized.endsWith("logs/gtnhrts")
                || normalized.contains("logs/rtsbuilding-dev");
    }
}
