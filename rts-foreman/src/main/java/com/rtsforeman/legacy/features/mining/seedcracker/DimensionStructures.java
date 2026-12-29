package com.rtsforeman.legacy.features.mining.seedcracker;

import com.rtsforeman.legacy.features.mining.seedcracker.SeedObservations.StructureType;

/** 每次进入新维度读取一次本机生成配置。未配置的模组结构仍可根据现场方块记录。 */
record DimensionStructures(boolean surface, int lootSpacing, boolean meteorites, int meteoriteDistance) {
    static DimensionStructures load(int dimension, String name) {
        int spacing = 0;
        try {
            Class<?> cls = Class.forName("ru.timeconqueror.lootgames.common.config.LGConfigs");
            Object general = cls.getField("GENERAL").get(null);
            Object wg = general.getClass().getField("worldGen").get(general);
            int value = ((Number) wg.getClass().getMethod("getWorldGenRhombusSize", int.class)
                    .invoke(wg, dimension)).intValue();
            if (value >= 5 && value <= 100) spacing = value;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // 可选模组缺失时不生成地牢候选。
        }
        boolean enabled = false;
        int distance = 707;
        try {
            Class<?> config = Class.forName("appeng.core.AEConfig");
            Object instance = config.getField("instance").get(null);
            distance = distanceFor(dimension, (String[]) config.getField("minMeteoriteDistance").get(instance));
            enabled = listed(dimension, (String[]) config.getField("meteoriteDimensionWhitelist").get(instance));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            // 无法确认维度白名单时保留现场识别。
        }
        return new DimensionStructures(VillageSurvey.surface(dimension, name), spacing, enabled, distance);
    }

    static int distanceFor(int dimension, String[] entries) {
        int fallback = 707;
        if (entries == null) return fallback;
        for (String entry : entries) {
            if (entry == null) continue;
            String[] pair = entry.split("=", 2);
            if (pair.length != 2) continue;
            try {
                int id = Integer.parseInt(pair[0].trim());
                int value = Math.max(8, Integer.parseInt(pair[1].trim()));
                if (id == dimension) return value;
                if (id == 0) fallback = value;
            } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    static boolean listed(int dimension, String[] entries) {
        if (entries == null) return false;
        String id = Integer.toString(dimension);
        for (String entry : entries) {
            if (entry != null && id.equals(entry.split(",", 2)[0].trim())) return true;
        }
        return false;
    }

    boolean predicts(StructureType type) {
        return switch (type) {
            case LOOTGAMES_DUNGEON -> lootSpacing > 0;
            case AE2_METEORITE -> meteorites;
            default -> surface;
        };
    }

    boolean hasPredictions() { return surface || lootSpacing > 0 || meteorites; }
}
