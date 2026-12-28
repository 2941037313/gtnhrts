package com.gtnhrts.features.mining.seedcracker;

import com.gtnhrts.features.mining.seedcracker.SeedObservations.OilSpringObs;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.LongPredicate;

/** NewHorizonsCoreMod OilGeneratorFix 的地表喷口。只验证低位，未观察到石油不构成反证。 */
final class OilSpringEvidence implements LongPredicate {
    // 原点已经给出散布序列时，四处独立喷口可补足两个缺失的近邻批次。
    static final int WITHOUT_NEIGHBORS = 4;
    static final Rules GTNH = new Rules(2, 8, 15, 11, 14, 8, .0001D * 60 * 1.8 * 3.5);
    static final OilSpringEvidence EMPTY = new OilSpringEvidence(GTNH, List.of());

    record Rules(int spacing, int minRadius, int maxRadius, int medium, int large, int armDrop,
                 double chanceLimit) {
        static Rules installed() {
            // 模组不是编译依赖。只在主线程读取一次，后台计算只持有数值。
            try {
                var config = Class.forName("com.dreammaster.modfixes.oilgen.OilGeneratorFix$OilConfig");
                int spacing = Math.max(1, config.getField("OilDepostMinDistance").getInt(null));
                int min = config.getField("OilSphereMinRadius").getInt(null);
                int max = config.getField("OilSphereMaxSize").getInt(null);
                int medium = config.getField("OilDepositThresholdMedium").getInt(null);
                int large = config.getField("OilDepositThresholdLarge").getInt(null);
                int drop = config.getField("OilFountainSizeLarge").getInt(null) / 2;
                double chance = config.getField("OilSphereChance").getDouble(null);
                double boost = config.getField("OilBiomeBoostFactor").getDouble(null);
                if (spacing <= 1024 && min >= 0 && max >= min && max <= 50 && large >= medium
                        && drop > 0 && drop <= 50 && chance > 0 && Double.isFinite(boost)) {
                    // 起始点的群系可能不在客户端视野内，使用允许的最大概率。
                    return new Rules(spacing, min, max, medium, large, drop,
                            Math.min(.2D, .0001D * chance) * 1.8D * Math.max(1, boost));
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // 旧版配置接口不可用时沿用整合包规则。独立的小矿和结构结果仍可通过。
            }
            return GTNH;
        }

        int first(int coord) {
            return spacing == 1 ? coord - 15 : Math.max(coord - 15, Math.floorDiv(coord, spacing * 16) * spacing * 16);
        }

        int last(int coord) {
            return spacing == 1 ? coord : Math.min(coord, Math.floorDiv(coord, spacing * 16) * spacing * 16 + 15);
        }

        boolean possible(int coord) {
            return Math.abs((long) coord) <= 30_000_000 && first(coord) <= last(coord);
        }
    }

    // Populate 先在生成区块内选起点，OilGeneratorFix 再各加 0..15。负坐标须向下取整。
    private record Window(OilSpringObs point, int x0, int x1, int z0, int z1) {
        Window(OilSpringObs p, Rules r) {
            this(p, r.first(p.x()), r.last(p.x()), r.first(p.z()), r.last(p.z()));
        }

        int area() { return (x1 - x0 + 1) * (z1 - z0 + 1); }

        boolean matches(long seed, long xStep, long zStep, Random rng, Rules rules) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    rng.setSeed((x * xStep + z * zStep) ^ seed);
                    // 两次概率抽样都发生，不能短路。接下来的两次决定地下中心高度。
                    double first = rng.nextDouble(), second = rng.nextDouble();
                    if (first > rules.chanceLimit && second > rules.chanceLimit) continue;
                    rng.nextInt(10);
                    rng.nextInt(5);
                    if (x + rng.nextInt(16) != point.x() || z + rng.nextInt(16) != point.z()) continue;
                    int radius = rules.minRadius + rng.nextInt(rules.maxRadius - rules.minRadius + 1);
                    if (radius >= rules.medium && (radius >= rules.large) == point.large()) return true;
                }
            }
            return false;
        }
    }

    private final Rules rules;
    private final List<Window> windows;

    OilSpringEvidence(Rules rules, List<OilSpringObs> samples) {
        this.rules = rules;
        windows = samples.stream().map(p -> new Window(p, rules))
                .sorted(Comparator.comparingInt(Window::area)).toList();
    }

    int size() { return windows.size(); }

    @Override
    public boolean test(long seed) {
        return test(seed, null);
    }

    // 每五份独立证据可容忍一处喷口变化。只有刚好差一次时，才花时间重放额外的邻区小矿。
    boolean test(long seed, LongPredicate extraNeighbor) {
        if (windows.isEmpty()) return false;
        int required = size() - size() / 5;
        int minimum = extraNeighbor == null ? required : size() - (size() + 1) / 5;
        int hits = count(seed, minimum, required);
        return hits >= required || hits >= minimum && extraNeighbor != null && extraNeighbor.test(seed);
    }

    int matches(long seed) { return count(seed, 0, size()); }

    private int count(long seed, int minimum, int required) {
        Random rng = new Random(seed);
        long xStep = rng.nextInt() / 2L * 2L + 1L, zStep = rng.nextInt() / 2L * 2L + 1L;
        int hits = 0, remaining = size();
        for (Window w : windows) {
            if (w.matches(seed, xStep, zStep, rng, rules)) hits++;
            remaining--;
            if (hits >= required || hits + remaining < minimum) break;
        }
        return hits;
    }

    /** 在结构搜索的候选上限之前过滤，同时保留原有核验结果，防止异服规则造成全盘误排。 */
    final class Filter implements LongPredicate {
        private final Set<Long> original = new LinkedHashSet<>();
        private volatile boolean full;

        @Override public boolean test(long seed) {
            if (!full) synchronized (original) {
                if (!full && original.add(seed) && original.size() > SeedResolution.MAX_CANDIDATES) full = true;
            }
            return OilSpringEvidence.this.test(seed);
        }

        List<Long> result(List<Long> filtered) {
            if (!filtered.isEmpty()) return filtered;
            synchronized (original) {
                return List.copyOf(original);
            }
        }
    }
}
