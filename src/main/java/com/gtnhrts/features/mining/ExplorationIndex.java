package com.gtnhrts.features.mining;

import com.gtnhrts.features.mining.seedcracker.GtnhSeedCrackerMath;
import com.gtnhrts.features.mining.seedcracker.LootGame;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureObs;
import com.gtnhrts.features.mining.seedcracker.SeedObservations.StructureType;
import com.gtnhrts.navigation.api.Goal;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.navigation.api.Goals;

import java.util.*;
import java.util.function.BiConsumer;

/** 距离按水平坐标计算，实测点另存高度。结构生成网格不能证明地形检查已通过，更不能提供地下入口的 Y。 */
public final class ExplorationIndex {
    private ExplorationIndex() {}

    public enum Evidence { CANDIDATE, BIOME_MATCH, MANUAL, OBSERVED }

    public enum Source {
        ALL, PREDICTED, OBSERVED, BIOME_MATCH, MANUAL;

        public boolean predicts() { return this == ALL || this == PREDICTED || this == BIOME_MATCH; }

        boolean accepts(Evidence evidence) {
            return switch (this) {
                case ALL -> true;
                case PREDICTED -> evidence == Evidence.CANDIDATE || evidence == Evidence.BIOME_MATCH;
                case OBSERVED -> evidence == Evidence.OBSERVED;
                case MANUAL -> evidence == Evidence.MANUAL;
                case BIOME_MATCH -> evidence == Evidence.BIOME_MATCH;
            };
        }
    }

    /** 同类条件取并集，来源、结构类型、关键词和范围需同时满足。 */
    public record Filter(Set<String> types, Source source) {
        public static final Filter ALL = new Filter(Set.of(), Source.ALL);
        public Filter { types = Set.copyOf(types); }

        public Filter toggle(String key) {
            Set<String> next = new HashSet<>(types);
            if (!next.remove(key)) {
                if (key.equals(StructureType.LOOTGAMES_DUNGEON.name())) next.removeIf(k -> k.startsWith("lootgames."));
                if (key.startsWith("lootgames.")) next.remove(StructureType.LOOTGAMES_DUNGEON.name());
                next.add(key);
            }
            return new Filter(next, source);
        }

        boolean includes(Point p) {
            return types.isEmpty() || types.contains(p.key) || p.game != null && types.contains(p.game.filterKey());
        }
    }

    public static final String SPAWNER = "dungeon.spawner";
    public static final String ENCHANT = "roguelike.enchant";

    public record Point(String key, String name, String aliases, int x, int z, Evidence evidence, LootGame game, int y) {
        public Point(String key, String name, String aliases, int x, int z, Evidence evidence, LootGame game) {
            this(key, name, aliases, x, z, evidence, game, -1);
        }

        public Point at(int x, int y, int z) {
            return new Point(key, name, aliases, x, z, evidence, game, y);
        }

        public boolean knownHeight() { return y >= 0 && y <= 255; }
        public boolean searchArea() { return ENCHANT.equals(key) && !knownHeight(); }

        public Point(String key, String name, String aliases, int x, int z, Evidence evidence) {
            this(key, name, aliases, x, z, evidence, null);
        }

        public long distanceSq(int px, int pz) {
            long dx = (long) x - px, dz = (long) z - pz;
            return dx * dx + dz * dz;
        }

        public boolean sampled() { return evidence == Evidence.OBSERVED || evidence == Evidence.MANUAL; }

        boolean matches(String query) {
            if (query.startsWith("#")) return key.equals(query);
            return query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)
                    || aliases.toLowerCase(Locale.ROOT).contains(query) || key.toLowerCase(Locale.ROOT).contains(query);
        }
    }

    /** 同一结构区块以现场记录为准。群系默认每种列最近一处，搜索后再列不同区域的同种群系。 */
    static List<Point> nearest(Collection<Point> points, boolean biomes, String text, Filter filter,
                               int x, int z, int radius) {
        String query = text.trim().toLowerCase(Locale.ROOT);
        record Cell(String key, int x, int y, int z) {}
        Map<Cell, Point> best = new HashMap<>();
        for (Point p : points) {
            if (p.distanceSq(x, z) > (long) radius * radius) continue;
            // 群系先按来源筛选再找最近样本。结构先合并同区块的观测，避免实测后仍出现旧预测。
            if (biomes && !filter.source.accepts(p.evidence)) continue;
            int shift = biomes ? 9 : 4;
            Cell cell = biomes && query.isEmpty() ? new Cell(p.key, 0, 0, 0)
                    : (ENCHANT.equals(p.key) || SPAWNER.equals(p.key)) ? new Cell(p.key, p.x, p.y, p.z)
                    : new Cell(p.key, p.x >> shift, 0, p.z >> shift);
            Point old = best.get(cell);
            if (old == null) {
                best.put(cell, p);
                continue;
            }
            boolean stronger = p.evidence.ordinal() > old.evidence.ordinal();
            long delta = p.distanceSq(x, z) - old.distanceSq(x, z);
            boolean nearer = delta < 0 || delta == 0 && stronger;
            if ((biomes || p.evidence == old.evidence) ? nearer : stronger) best.put(cell, p);
        }
        return best.values().stream()
                .filter(p -> filter.source.accepts(p.evidence) && filter.includes(p) && p.matches(query))
                .sorted(Comparator.comparingLong((Point p) -> p.distanceSq(x, z))
                .thenComparing(Point::key).thenComparingInt(Point::x).thenComparingInt(Point::z).thenComparingInt(Point::y)).limit(256).toList();
    }

    /** 从中心向外逐圈采样，支持每 tick 暂停和续算。AE2 用方块网格，LootGames 逐区块校验。 */
    static final class Grid {
        private final StructureObs model;
        private final int cx, cz, stride, maxRing;
        private int ring, edge;
        private final long seed;

        Grid(long seed, StructureObs model, int x, int z, int radius) {
            this(seed, model, x, z, radius, model == null ? 64 : switch (model.type.kind) {
                case AE2_METEORITE_GRID -> Math.max(80, model.spacing);
                case LOOTGAMES_RHOMBUS -> 16;
                default -> model.spacing * 16;
            });
        }

        Grid(long seed, StructureObs model, int x, int z, int radius, int stride) {
            this.model = model;
            this.seed = seed & ((1L << 48) - 1);
            this.stride = stride;
            cx = Math.floorDiv(x, stride);
            cz = Math.floorDiv(z, stride);
            maxRing = (radius + stride - 1) / stride;
        }

        boolean done() { return ring > maxRing; }

        void next(BiConsumer<Integer, Integer> emit) {
            int rx = cx, rz = cz;
            if (ring > 0) {
                int side = 2 * ring, delta = edge % side - ring;
                switch (edge / side) {
                    case 0 -> { rx += delta; rz -= ring; }
                    case 1 -> { rx += ring; rz += delta; }
                    case 2 -> { rx -= delta; rz += ring; }
                    case 3 -> { rx -= ring; rz -= delta; }
                }
            }
            if (++edge >= 8 * ring) { ring++; edge = 0; }
            if (model == null) {
                emit.accept(rx * stride + 8, rz * stride + 8);
                return;
            }
            StructureType type = model.type;
            if (type == StructureType.LOOTGAMES_DUNGEON) {
                StructureObs probe = new StructureObs(type, rx, rz, model.spacing, model.offsetRange);
                if (probe.isValidRegionOffset() && GtnhSeedCrackerMath.matchesStructureFull(seed, probe))
                    emit.accept(probe.blockX, probe.blockZ);
                return;
            }
            if (type == StructureType.AE2_METEORITE) {
                int[] location = GtnhSeedCrackerMath.predictAe2MeteoriteBlock(seed, rx, rz, stride);
                emit.accept(location[0], location[1]);
                return;
            }
            int[] chunk = type == StructureType.GTNH_OCEAN_MONUMENT
                    ? GtnhSeedCrackerMath.predictTriangularStructureChunk(seed, rx, rz, type.salt, model.spacing, model.offsetRange)
                    : GtnhSeedCrackerMath.predictStructureChunk(seed, rx, rz, type.salt, model.spacing, model.offsetRange);
            emit.accept(chunk[0] * 16 + 8, chunk[1] * 16 + 8);
        }
    }

    public record Approach(int x, int y, int z) implements Goal {
        public Approach(int x, int z) { this(x, -1, z); }

        @Override public BlockPos3 approachFrom(BlockPos3 start) {
            return new BlockPos3(x, y < 0 ? start.y : y, z);
        }

        private int verticalGap(int py) { return y < 0 ? 0 : Math.max(0, Math.abs(y - py) - 2); }

        @Override public boolean isInGoal(int px, int py, int pz) {
            return Math.abs(x - px) <= 5 && Math.abs(z - pz) <= 5 && verticalGap(py) == 0;
        }
        @Override public double heuristic(int px, int py, int pz) {
            return Goals.blockHeuristic(Math.max(0, Math.abs(x - px) - 5), verticalGap(py), Math.max(0, Math.abs(z - pz) - 5));
        }
    }
}
