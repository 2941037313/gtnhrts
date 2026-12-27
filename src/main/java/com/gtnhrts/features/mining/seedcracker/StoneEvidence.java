package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.math.PureXstr;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;

/**
 * WorldgenStone 在主世界用完整种子决定岩体位置和形状，与地表群系生成器无关。
 * 只核对已观察到的岩石，空气、矿脉、挖空的方块都不能作为反证。
 */
final class StoneEvidence implements LongPredicate {
    record Deposit(int material, int minY, int maxY, int size, int probability, int amount) {}
    record Rock(int x, int y, int z, int material) {}

    private static final int MAX_CHECKS = 16;
    private static final int MIN_CHECKS = 6;
    private record Source(Deposit deposit, int x, int z, long chanceSalt, long positionSalt) {}
    private record Check(Rock rock, Source[] sources) {}
    private final List<Check> checks = new ArrayList<>();

    StoneEvidence(List<Deposit> deposits, List<Rock> samples) {
        // 一个区块最多取一处，优先选相互远离的岩体，避免把一团花岗岩数几十次。
        var remaining = new ArrayList<>(samples);
        while (!remaining.isEmpty() && checks.size() < MAX_CHECKS) {
            int best = 0;
            long farthest = -1;
            for (int i = 0; i < remaining.size(); i++) {
                Rock r = remaining.get(i);
                long nearest = Long.MAX_VALUE;
                for (Check check : checks) {
                    long dx = r.x - check.rock.x, dz = r.z - check.rock.z;
                    nearest = Math.min(nearest, dx * dx + dz * dz);
                }
                if (nearest > farthest) {
                    farthest = nearest;
                    best = i;
                }
            }
            Rock rock = remaining.remove(best);
            var sources = new ArrayList<Source>();
            for (var def : deposits) {
                if (def.material != rock.material || def.size < 16 || def.size > 1024
                        || def.maxY <= def.minY || def.amount < 1 || def.amount > 16) continue;
                int radius = def.size / 16;
                for (int x = (rock.x - radius) >> 4; x <= (rock.x + radius) >> 4; x++) {
                    for (int z = (rock.z - radius) >> 4; z <= (rock.z + radius) >> 4; z++) {
                        int offset = def.material + def.size;
                        sources.add(new Source(def, x * 16, z * 16, packed(x, z) + offset,
                                packed(x * 16, z * 16) + offset));
                    }
                }
            }
            if (sources.isEmpty()) continue;
            checks.add(new Check(rock, sources.toArray(Source[]::new)));
            remaining.removeIf(r -> (r.x >> 4) == (rock.x >> 4) && (r.z >> 4) == (rock.z >> 4));
        }
    }

    boolean ready() { return checks.size() >= MIN_CHECKS; }

    private static long packed(int x, int z) {
        return ((x & 0x0fffffffL) << 28) | (z & 0x0fffffffL);
    }

    @Override
    public boolean test(long worldSeed) {
        if (!ready()) return false;
        var rng = new PureXstr(worldSeed);
        int misses = checks.size() / 8;
        for (var check : checks) {
            if (!covered(check, worldSeed, rng) && --misses < 0) return false;
        }
        return true;
    }

    private static boolean covered(Check check, long seed, PureXstr rng) {
        var r = check.rock;
        for (var s : check.sources) {
            var d = s.deposit;
            rng.setSeed(seed ^ s.chanceSalt);
            if (d.probability > 1 && rng.nextInt(d.probability) != 0) continue;
            rng.setSeed(seed ^ s.positionSalt);
            int radius = d.size / 16;
            for (int i = 0; i < d.amount; i++) {
                int dx = r.x - s.x - rng.nextInt(16);
                int dy = r.y - d.minY - rng.nextInt(d.maxY - d.minY);
                int dz = r.z - s.z - rng.nextInt(16);
                double wx = scale(rng.nextInt(20)), wy = scale(rng.nextInt(20) / 2), wz = scale(rng.nextInt(20));
                // GT 的负侧边界向内缩一格，正侧则由椭球方程决定。
                if (dx < -(int) (radius / wx - 1) || dy < -(int) (radius / wy - 1)
                        || dz < -(int) (radius / wz - 1)) continue;
                if (square(dz * wz) + square(dx * wx) + square(dy * wy) <= radius * radius + 1) return true;
            }
        }
        return false;
    }

    private static double scale(int index) {
        return index < 2 ? 1 : index < 4 ? 1.333333 : index < 8 ? 2 : 4;
    }

    private static double square(double v) { return v * v; }
}
