package com.rtsforeman.legacy.features.mining;

import com.rtsforeman.legacy.features.mining.seedcracker.GtnhSeedCrackerMath;

import java.util.Random;

/** Roguelike 1.6.6 的地牢选址。地形、房间布局和服务器配置都会影响实际结果。 */
record WizardDungeon(int spacing, int range) {
    static WizardDungeon configured(int dimension) {
        try {
            Class<?> config = Class.forName("greymerk.roguelike.config.RogueConfig");
            if (!(boolean) config.getMethod("getBoolean", config).invoke(null, config.getField("DONATURALSPAWN").get(null)))
                return null;
            var readList = config.getMethod("getIntList", config);
            var allow = (java.util.List<?>) readList.invoke(null, config.getField("DIMENSIONWL").get(null));
            var deny = (java.util.List<?>) readList.invoke(null, config.getField("DIMENSIONBL").get(null));
            if ((!allow.isEmpty() && !allow.contains(dimension)) || deny.contains(dimension)) return null;
            int frequency = (int) config.getMethod("getInt", config).invoke(null, config.getField("SPAWNFREQUENCY").get(null));
            return fromFrequency(frequency);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static WizardDungeon fromFrequency(int frequency) {
        if (frequency < 0 || frequency > 10000) return null;
        int spacing = Math.max(8, 32 * frequency / 10);
        return new WizardDungeon(spacing, spacing - Math.max(2, 8 * frequency / 10));
    }

    record Area(int x, int z) {}

    Area center(long seed, int rx, int rz) {
        int[] chunk = GtnhSeedCrackerMath.predictStructureChunk(seed, rx, rz, 10387312L, spacing, range);
        return new Area(chunk[0] * 16 + 4, chunk[1] * 16 + 4);
    }

    // Forge 的区块随机源。每次只查询一个候选位置的群系，避免一次跑完 50 次地形查询。
    static final class Attempts {
        private final Area center;
        private final Random random;
        private int remaining = 50;

        Attempts(long seed, Area center) {
            this.center = center;
            random = new Random(seed);
            random.setSeed(((random.nextLong() >> 3) * (center.x >> 4)
                    + (random.nextLong() >> 3) * (center.z >> 4)) ^ seed);
        }

        Area next() {
            if (remaining-- <= 0) return null;
            int radius = 40 + random.nextInt(60);
            double angle = random.nextDouble() * 2 * Math.PI;
            return new Area(center.x + (int) (Math.cos(angle) * radius), center.z + (int) (Math.sin(angle) * radius));
        }
    }
}
