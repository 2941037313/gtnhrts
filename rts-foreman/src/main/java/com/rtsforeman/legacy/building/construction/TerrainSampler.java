package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 场地整平的地表采样器：逐 (x,z) 列自上而下找「地表实体方块」，并记录应清理的覆盖物。
 *
 * <p>跳过并报告：未加载区块、液体、不可破坏方块、带 TileEntity 的机器/容器、受保护位置、玩家所在列、
 * 选区及紧邻下方均没有地表（虚空）。底面下方一格只读作支撑，绝不加入清理列表。</p>
 *
 * <p>纯逻辑：只依赖 {@link BuildWorldView}，不直接依赖 Minecraft 运行时。</p>
 */
public final class TerrainSampler {
    private TerrainSampler() {
    }

    public enum SkipReason {
        UNLOADED,
        NO_SURFACE,
        LIQUID,
        UNBREAKABLE,
        TILE_ENTITY,
        PROTECTED,
        PLAYER,
        OUT_OF_RANGE;

        public String label() {
            switch (this) {
                case UNLOADED:
                    return RtsI18n.zhEn("未加载", "unloaded");
                case NO_SURFACE:
                    return RtsI18n.zhEn("无地表", "no surface");
                case LIQUID:
                    return RtsI18n.zhEn("液体", "liquid");
                case UNBREAKABLE:
                    return RtsI18n.zhEn("不可破坏", "unbreakable");
                case TILE_ENTITY:
                    return RtsI18n.zhEn("机器/容器", "tile entity");
                case PROTECTED:
                    return RtsI18n.zhEn("受保护", "protected");
                case PLAYER:
                    return RtsI18n.zhEn("玩家所在", "player");
                case OUT_OF_RANGE:
                    return RtsI18n.zhEn("超出世界高度", "out of height");
                default:
                    return name();
            }
        }
    }

    /** 一个 (x,z) 列的采样结果；{@link #skipReason} 非空时该列被跳过。 */
    public static final class Column {
        public final int x;
        public final int z;
        /** 地表实心方块的 y；被跳过时为 {@link Integer#MIN_VALUE}。 */
        public final int surfaceY;
        public final SkipReason skipReason;
        /** 地表上方、可清除覆盖物（草/花/雪层/树叶等）的 y，升序。 */
        public final int[] coverYs;

        private static final int[] NO_COVER = new int[0];

        public Column(int x, int z, int surfaceY, int[] coverYs) {
            this.x = x;
            this.z = z;
            this.surfaceY = surfaceY;
            this.skipReason = null;
            this.coverYs = coverYs == null ? NO_COVER : coverYs;
        }

        public Column(int x, int z, SkipReason reason) {
            this.x = x;
            this.z = z;
            this.surfaceY = Integer.MIN_VALUE;
            this.skipReason = reason == null ? SkipReason.NO_SURFACE : reason;
            this.coverYs = NO_COVER;
        }

        public boolean isSkipped() {
            return skipReason != null;
        }

        @Override
        public String toString() {
            return isSkipped()
                    ? "Column(" + x + "," + z + " skip=" + skipReason + ")"
                    : "Column(" + x + "," + z + " surfaceY=" + surfaceY + " cover=" + coverYs.length + ")";
        }
    }

    /** 整个选区的采样结果。 */
    public static final class Sample {
        public final AreaBox box;
        public final int minScanY;
        public final int maxScanY;
        public final List<Column> columns;
        public final List<Column> validColumns;
        public final List<Column> skippedColumns;
        public final Map<SkipReason, Integer> skipCounts;
        /** 有效地表高度的众数；没有有效列时为 {@link Integer#MIN_VALUE}。并列时取较低高度。 */
        public final int modeSurfaceY;
        /** 有效地表高度的下中位数；没有有效列时为 {@link Integer#MIN_VALUE}。 */
        public final int medianSurfaceY;
        public final int minSurfaceY;
        public final int maxSurfaceY;

        private Sample(AreaBox box, int minScanY, int maxScanY, List<Column> columns) {
            this.box = box;
            this.minScanY = minScanY;
            this.maxScanY = maxScanY;
            this.columns = Collections.unmodifiableList(columns);
            List<Column> valid = new ArrayList<>();
            List<Column> skipped = new ArrayList<>();
            Map<SkipReason, Integer> counts = new EnumMap<>(SkipReason.class);
            TreeMap<Integer, Integer> freq = new TreeMap<>();
            for (Column c : columns) {
                if (c.isSkipped()) {
                    skipped.add(c);
                    counts.merge(c.skipReason, 1, Integer::sum);
                } else {
                    valid.add(c);
                    freq.merge(c.surfaceY, 1, Integer::sum);
                }
            }
            this.validColumns = Collections.unmodifiableList(valid);
            this.skippedColumns = Collections.unmodifiableList(skipped);
            this.skipCounts = Collections.unmodifiableMap(counts);
            int mode = Integer.MIN_VALUE;
            int bestCount = 0;
            for (Map.Entry<Integer, Integer> e : freq.entrySet()) {
                if (e.getValue() > bestCount) {
                    bestCount = e.getValue();
                    mode = e.getKey();
                }
            }
            this.modeSurfaceY = mode;
            int median = Integer.MIN_VALUE;
            int min = Integer.MIN_VALUE;
            int max = Integer.MIN_VALUE;
            if (!valid.isEmpty()) {
                int[] heights = new int[valid.size()];
                for (int i = 0; i < heights.length; i++) heights[i] = valid.get(i).surfaceY;
                java.util.Arrays.sort(heights);
                median = heights.length % 2 == 1 ? heights[heights.length / 2] : heights[heights.length / 2 - 1];
                min = heights[0];
                max = heights[heights.length - 1];
            }
            this.medianSurfaceY = median;
            this.minSurfaceY = min;
            this.maxSurfaceY = max;
        }

        public int totalColumns() {
            return columns.size();
        }

        public int validCount() {
            return validColumns.size();
        }

        public int skippedCount() {
            return skippedColumns.size();
        }

        /** 有效地表高度范围描述，例如 {@code 62..66}；无有效列时为 {@code --}。 */
        public String heightRangeText() {
            if (validColumns.isEmpty()) return "--";
            return minSurfaceY == maxSurfaceY ? Integer.toString(minSurfaceY) : (minSurfaceY + ".." + maxSurfaceY);
        }
    }

    /** 采样 {@code box} 内全部 XZ 列；调用方保证 view 非空。 */
    public static Sample sample(BuildWorldView view, AreaBox box) {
        if (view == null || box == null) {
            throw new IllegalArgumentException("view and box are required");
        }
        int minScanY = Math.max(1, box.minY);
        int maxScanY = Math.min(255, box.maxY);
        List<Column> cols = new ArrayList<>(Math.max(0, box.columnCount()));
        if (minScanY > maxScanY) {
            for (int x = box.minX; x <= box.maxX; x++) {
                for (int z = box.minZ; z <= box.maxZ; z++) {
                    cols.add(new Column(x, z, SkipReason.OUT_OF_RANGE));
                }
            }
        } else {
            for (int x = box.minX; x <= box.maxX; x++) {
                for (int z = box.minZ; z <= box.maxZ; z++) {
                    cols.add(sampleColumn(view, x, z, minScanY, maxScanY));
                }
            }
        }
        return new Sample(box, minScanY, maxScanY, cols);
    }

    private static Column sampleColumn(BuildWorldView view, int x, int z, int minScanY, int maxScanY) {
        if (!view.isLoaded(x, minScanY, z)) return new Column(x, z, SkipReason.UNLOADED);
        // 玩家站在列内（含选区上方 1 格）时整列跳过，避免挖到玩家脚下或把方块填到玩家身上。
        for (int y = minScanY; y <= maxScanY + 1; y++) {
            if (view.isPlayerAt(x, y, z)) return new Column(x, z, SkipReason.PLAYER);
        }
        List<Integer> cover = new ArrayList<>();
        for (int y = maxScanY; y >= minScanY; y--) {
            if (view.isAir(x, y, z)) continue;
            if (view.isLiquid(x, y, z)) return new Column(x, z, SkipReason.LIQUID);
            if (view.isProtected(x, y, z)) return new Column(x, z, SkipReason.PROTECTED);
            if (view.isClearableCover(x, y, z)) {
                cover.add(y);
                continue;
            }
            if (view.isUnbreakable(x, y, z)) return new Column(x, z, SkipReason.UNBREAKABLE);
            if (view.hasTileEntity(x, y, z)) return new Column(x, z, SkipReason.TILE_ENTITY);
            if (!view.isSolidSupport(x, y, z)) {
                // 火把/按钮等非实心装饰：按可清除覆盖物处理，不计作地表。
                cover.add(y);
                continue;
            }
            return surface(x, z, y, cover);
        }
        int below = minScanY - 1;
        if (supportsFloor(view, x, below, z)) return surface(x, z, below, cover);
        return new Column(x, z, SkipReason.NO_SURFACE);
    }

    static boolean supportsFloor(BuildWorldView view, int x, int y, int z) {
        // isProtected includes "outside work area". It gates edits, not read-only support.
        return y >= 0 && view.isLoaded(x, y, z) && !view.isAir(x, y, z)
                && !view.isLiquid(x, y, z)
                && !view.hasTileEntity(x, y, z) && !view.isClearableCover(x, y, z)
                && view.isSolidSupport(x, y, z);
    }

    /** The first layer only reads support below the box. All build cells still require permission. */
    static boolean permitsPlacement(AreaBox box, BuildWorldView view, int x, int y, int z) {
        if (!box.contains(x, y, z) || view.isProtected(x, y, z)) return false;
        return y == box.minY ? supportsFloor(view, x, y - 1, z) : !view.isProtected(x, y - 1, z);
    }

    private static Column surface(int x, int z, int y, List<Integer> cover) {
        int[] coverYs = new int[cover.size()];
        for (int i = 0; i < cover.size(); i++) coverYs[i] = cover.get(cover.size() - 1 - i);
        return new Column(x, z, y, coverYs);
    }
}
