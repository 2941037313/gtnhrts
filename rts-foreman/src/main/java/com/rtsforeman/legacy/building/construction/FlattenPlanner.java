package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 场地整平规划（纯逻辑）：采样地表 → 选参考高度 y0 → 生成 cut/fill 列表与填充材料需求。
 *
 * <ul>
 *   <li>y0 默认取有效列地表高度的众数（并列取较低者）；也可由调用方指定。</li>
 *   <li>surface &gt; y0：挖掉 {@code y0+1..surface}；surface &lt; y0：填 {@code surface+1..y0}；
 *       y0 以下的方块一律不动。</li>
 *   <li>覆盖物（草/花/雪层/树叶）无论高度都列入清理；</li>
 *   <li>挖/填范围内如遇不可破坏、带 TE、受保护、液体、玩家列 → 整列跳过并计入 skipCounts；</li>
 *   <li>填充材料默认从圆石/泥土/石头中选库存足够的第一种（用户可指定）；</li>
 *   <li>整平后再次以显式 y0 调用本规划，若 {@code needsWork()==false} 即验证通过。</li>
 * </ul>
 */
public final class FlattenPlanner {
    private FlattenPlanner() {
    }

    /** 默认填充材料优先级：圆石 → 泥土 → 石头。 */
    public static final List<ItemKey> DEFAULT_FILL_ITEMS = Collections.unmodifiableList(java.util.Arrays.asList(
            ItemKey.of("minecraft:cobblestone", 0, RtsI18n.zhEn("圆石", "Cobblestone")),
            ItemKey.of("minecraft:dirt", 0, RtsI18n.zhEn("泥土", "Dirt")),
            ItemKey.of("minecraft:stone", 0, RtsI18n.zhEn("石头", "Stone"))
    ));

    /** 规划过程中新增跳过的列（采样阶段之外：挖/填范围安全检查）。 */
    public static final class SkippedColumn {
        public final int x;
        public final int z;
        public final TerrainSampler.SkipReason reason;

        public SkippedColumn(int x, int z, TerrainSampler.SkipReason reason) {
            this.x = x;
            this.z = z;
            this.reason = reason == null ? TerrainSampler.SkipReason.PROTECTED : reason;
        }

        @Override
        public String toString() {
            return "(" + x + "," + z + ":" + reason + ")";
        }
    }

    /** 整平计划快照（不可变）。 */
    public static final class Plan {
        public final AreaBox box;
        /** 已解析的参考高度（也写入 BuildOrder.resolvedY）。 */
        public final int y0;
        public final boolean autoY;
        public final TerrainSampler.Sample sample;
        /** 待挖/清理的方块，按「高→低、近→远无关」的稳定顺序：y 降序、x、z。 */
        public final List<BlockPos3> cut;
        /** 待填充的位置，按 y 升序、x、z（自底向上，便于支撑链）。 */
        public final List<BlockPos3> fill;
        public final List<SkippedColumn> skipped;
        public final Map<TerrainSampler.SkipReason, Integer> skipCounts;
        public final int totalColumns;
        public final int validColumnCount;
        /** 选定的填充材料（即使无需填充也会给出，供 UI 展示）。 */
        public final ItemKey fillItem;
        public final boolean fillItemExplicit;
        /** 默认/指定填充材料的库存视图。 */
        public final Map<ItemKey, Integer> fillStock;
        public final int fillAvailable;
        public final List<String> warnings;

        private Plan(AreaBox box, int y0, boolean autoY, TerrainSampler.Sample sample,
                     List<BlockPos3> cut, List<BlockPos3> fill,
                     List<SkippedColumn> skipped, Map<TerrainSampler.SkipReason, Integer> skipCounts,
                     int totalColumns, int validColumnCount,
                     ItemKey fillItem, boolean fillItemExplicit, Map<ItemKey, Integer> fillStock,
                     int fillAvailable, List<String> warnings) {
            this.box = box;
            this.y0 = y0;
            this.autoY = autoY;
            this.sample = sample;
            this.cut = Collections.unmodifiableList(cut);
            this.fill = Collections.unmodifiableList(fill);
            this.skipped = Collections.unmodifiableList(skipped);
            this.skipCounts = Collections.unmodifiableMap(skipCounts);
            this.totalColumns = totalColumns;
            this.validColumnCount = validColumnCount;
            this.fillItem = fillItem;
            this.fillItemExplicit = fillItemExplicit;
            this.fillStock = Collections.unmodifiableMap(fillStock);
            this.fillAvailable = fillAvailable;
            this.warnings = Collections.unmodifiableList(warnings);
        }

        public boolean hasCut() {
            return !cut.isEmpty();
        }

        public boolean hasFill() {
            return !fill.isEmpty();
        }

        public boolean needsWork() {
            return !cut.isEmpty() || !fill.isEmpty();
        }

        /** 无任何待挖/待填（已整平；跳过列仍可能不为 y0）。 */
        public boolean isFlat() {
            return validColumnCount > 0 && !needsWork();
        }

        public boolean fillEnough() {
            return fillAvailable >= fill.size();
        }

        public int skippedCount() {
            return skipped.size();
        }

        public int cutCount() {
            return cut.size();
        }

        public int fillCount() {
            return fill.size();
        }

        /** 跳过原因汇总，例如「液体 1、受保护 2」。 */
        public String skipSummary() {
            if (skipCounts.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<TerrainSampler.SkipReason, Integer> e : skipCounts.entrySet()) {
                if (sb.length() > 0) sb.append(RtsI18n.zhEn("、", ", "));
                sb.append(e.getKey().label()).append(' ').append(e.getValue());
            }
            return sb.toString();
        }

        /** 一行摘要（UI 可直接展示）。 */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(RtsI18n.zhEn("参考高度 y=", "Target y=")).append(y0);
            if (autoY) sb.append(RtsI18n.zhEn("（众数）", " (mode)"));
            sb.append(RtsI18n.zhEn("；挖 ", "; cut ")).append(cut.size())
                    .append(RtsI18n.zhEn(" 格 / 填 ", " / fill ")).append(fill.size())
                    .append(RtsI18n.zhEn(" 格", " blocks"));
            if (!skipped.isEmpty()) {
                sb.append(RtsI18n.zhEn(" / 跳过 ", " / skipped ")).append(skipped.size())
                        .append(RtsI18n.zhEn(" 列（", " cols (")).append(skipSummary()).append("）");
            }
            if (!fill.isEmpty()) {
                sb.append(RtsI18n.zhEn("；填充材料：", "; fill item: ")).append(fillItem.displayName)
                        .append(RtsI18n.zhEn("（库存 ", " (stock ")).append(fillAvailable)
                        .append('/').append(fill.size()).append("）");
            }
            return sb.toString();
        }
    }

    /**
     * 生成整平计划。
     *
     * @param view             只读世界视图
     * @param box              选区快照
     * @param targetY          指定 y0；null = 自动（地表众数）
     * @param preferredFillItem 指定填充材料注册 ID（如 {@code minecraft:dirt}）；空/null = 自动
     * @param stock            当前可用库存（玩家背包 + 仓储快照），仅用于统计与选材
     */
    public static Plan plan(BuildWorldView view, AreaBox box, Integer targetY,
                            String preferredFillItem, Map<ItemKey, Integer> stock) {
        if (view == null || box == null) throw new IllegalArgumentException("view and box are required");
        List<String> warnings = new ArrayList<>();
        TerrainSampler.Sample sample = TerrainSampler.sample(view, box);

        final boolean autoY = targetY == null;
        int y0;
        if (autoY) {
            y0 = sample.validColumns.isEmpty()
                    ? Math.max(1, Math.min(255, box.minY))
                    : sample.modeSurfaceY;
        } else {
            // A floor immediately below the area puts the first machine inside it.
            int lo = Math.max(0, box.minY - 1);
            int hi = Math.min(255, box.maxY);
            y0 = targetY;
            if (y0 < lo || y0 > hi) {
                int clamped = Math.max(lo, Math.min(hi, y0));
                warnings.add(RtsI18n.zhEnf("参考高度 y=%d 超出可用范围，已改为 y=%d",
                        "Target y=%d is outside the usable range; using y=%d", y0, clamped));
                y0 = clamped;
            }
        }
        if (sample.validColumns.isEmpty()) {
            warnings.add(RtsI18n.zhEn("选区内没有有效地表列（全部被跳过）",
                    "No valid surface columns in the area (all skipped)"));
        }
        if (y0 + 1 < box.minY || y0 + 1 > box.maxY || y0 + 1 > 255) {
            warnings.add(RtsI18n.zhEnf("整平高度 y=%d 上方在选区内没有放置空间（设备需要 y=%d 在选区内，请把选区向上扩 1 格）",
                    "No placement room above flatten height y=%d inside the area (device needs y=%d inside; extend the area 1 block upward)",
                    y0, y0 + 1));
        }

        LinkedHashSet<BlockPos3> cutSet = new LinkedHashSet<>();
        List<BlockPos3> fill = new ArrayList<>();
        List<SkippedColumn> skipped = new ArrayList<>();
        Map<TerrainSampler.SkipReason, Integer> skipCounts = new EnumMap<>(TerrainSampler.SkipReason.class);
        skipCounts.putAll(sample.skipCounts);
        for (TerrainSampler.Column c : sample.skippedColumns) {
            skipped.add(new SkippedColumn(c.x, c.z, c.skipReason));
        }

        for (TerrainSampler.Column c : sample.validColumns) {
            final int x = c.x, z = c.z;
            TerrainSampler.SkipReason reject = null;
            List<BlockPos3> columnCut = new ArrayList<>();
            // Never excavate down to an unsupported cell outside the work area.
            if (y0 < box.minY && c.surfaceY > y0 && !TerrainSampler.supportsFloor(view, x, y0, z)) {
                skipped.add(new SkippedColumn(x, z, TerrainSampler.SkipReason.NO_SURFACE));
                skipCounts.merge(TerrainSampler.SkipReason.NO_SURFACE, 1, Integer::sum);
                continue;
            }

            // 覆盖物：无论 y0 高低都要清掉（草/花/雪层/树叶等）。
            for (int y : c.coverYs) {
                if (!box.containsY(y)) {
                    reject = TerrainSampler.SkipReason.OUT_OF_RANGE;
                    break;
                }
                if (view.isUnbreakable(x, y, z)) {
                    reject = TerrainSampler.SkipReason.UNBREAKABLE;
                    break;
                }
                if (view.hasTileEntity(x, y, z)) {
                    reject = TerrainSampler.SkipReason.TILE_ENTITY;
                    break;
                }
                if (view.isProtected(x, y, z)) {
                    reject = TerrainSampler.SkipReason.PROTECTED;
                    break;
                }
                columnCut.add(new BlockPos3(x, y, z));
            }

            if (reject == null && c.surfaceY > y0) {
                for (int y = y0 + 1; y <= c.surfaceY; y++) {
                    if (y < 1 || y > 255 || !box.containsY(y)) {
                        reject = TerrainSampler.SkipReason.OUT_OF_RANGE;
                        break;
                    }
                    if (view.isUnbreakable(x, y, z)) {
                        reject = TerrainSampler.SkipReason.UNBREAKABLE;
                        break;
                    }
                    if (view.hasTileEntity(x, y, z)) {
                        reject = TerrainSampler.SkipReason.TILE_ENTITY;
                        break;
                    }
                    if (view.isProtected(x, y, z)) {
                        reject = TerrainSampler.SkipReason.PROTECTED;
                        break;
                    }
                    if (view.isLiquid(x, y, z)) {
                        reject = TerrainSampler.SkipReason.LIQUID;
                        break;
                    }
                    columnCut.add(new BlockPos3(x, y, z));
                }
            } else if (reject == null && c.surfaceY < y0) {
                for (int y = c.surfaceY + 1; y <= y0; y++) {
                    if (y < 1 || y > 255 || !box.containsY(y)) {
                        reject = TerrainSampler.SkipReason.OUT_OF_RANGE;
                        break;
                    }
                    if (!(view.isAir(x, y, z) || view.isClearableCover(x, y, z))) {
                        // 上方出现非空气/非覆盖物（理论上不会发生，除非世界在采样后变化）：保守跳过。
                        reject = TerrainSampler.SkipReason.PROTECTED;
                        break;
                    }
                    if (view.isProtected(x, y, z)) {
                        reject = TerrainSampler.SkipReason.PROTECTED;
                        break;
                    }
                }
            }

            if (reject != null) {
                skipped.add(new SkippedColumn(x, z, reject));
                skipCounts.merge(reject, 1, Integer::sum);
                continue;
            }
            cutSet.addAll(columnCut);
            if (c.surfaceY < y0) {
                for (int y = c.surfaceY + 1; y <= y0; y++) fill.add(new BlockPos3(x, y, z));
            }
        }

        List<BlockPos3> cut = new ArrayList<>(cutSet);
        cut.sort(Comparator.comparingInt((BlockPos3 p) -> -p.y)
                .thenComparingInt(p -> p.x).thenComparingInt(p -> p.z));
        fill.sort(Comparator.comparingInt((BlockPos3 p) -> p.y)
                .thenComparingInt(p -> p.x).thenComparingInt(p -> p.z));

        // ---- 填充材料 ----
        // 填材只支持默认的圆石/泥土/石头（保证是可自动合成/采集的普通方块）；无法识别的指定值回退自动选择。
        ItemKey explicit = null;
        String pref = preferredFillItem == null ? "" : preferredFillItem.trim();
        if (!pref.isEmpty()) {
            for (ItemKey def : DEFAULT_FILL_ITEMS) {
                if (def.registryId.equalsIgnoreCase(pref)) {
                    explicit = def;
                    break;
                }
            }
            if (explicit == null) {
                warnings.add(RtsI18n.zhEnf("无法识别填充材料「%s」（仅支持圆石/泥土/石头），已改为自动选择",
                        "Unknown fill item '%s' (only cobblestone/dirt/stone are supported); using auto", pref));
            }
        }
        final boolean fillItemExplicit = explicit != null;
        ItemKey fillItem;
        if (fillItemExplicit) {
            fillItem = explicit;
        } else {
            fillItem = DEFAULT_FILL_ITEMS.get(0);
            int bestAvail = -1;
            for (ItemKey candidate : DEFAULT_FILL_ITEMS) {
                int avail = available(stock, candidate);
                if (avail >= fill.size()) {
                    fillItem = candidate;
                    break;
                }
                if (avail > bestAvail) {
                    bestAvail = avail;
                    fillItem = candidate;
                }
            }
        }
        Map<ItemKey, Integer> fillStock = new LinkedHashMap<>();
        if (fillItemExplicit) {
            fillStock.put(fillItem, available(stock, fillItem));
        } else {
            for (ItemKey candidate : DEFAULT_FILL_ITEMS) fillStock.put(candidate, available(stock, candidate));
        }
        int fillAvailable = available(stock, fillItem);
        if (!fill.isEmpty() && fillAvailable < fill.size()) {
            warnings.add(RtsI18n.zhEnf("填充材料不足：需要 %d 个%s，当前可用 %d 个（可补足后重试）",
                    "Not enough fill material: need %d %s, available %d (restock and retry)",
                    fill.size(), fillItem.displayName, fillAvailable));
        }

        int totalColumns = sample.totalColumns();
        int validColumnCount = totalColumns - skipped.size();
        return new Plan(box, y0, autoY, sample, cut, fill, skipped, skipCounts,
                totalColumns, validColumnCount, fillItem, fillItemExplicit, fillStock, fillAvailable, warnings);
    }

    /**
     * 统计库存中某物品的可用数量（精确 canonical 优先，其次按 ItemKey.matches 兼容通配）。
     */
    public static int available(Map<ItemKey, Integer> stock, ItemKey item) {
        if (stock == null || stock.isEmpty() || item == null) return 0;
        int sum = 0;
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            Integer v = e.getValue();
            if (v == null || v <= 0 || e.getKey() == null) continue;
            if (e.getKey().canonicalKey().equals(item.canonicalKey())) sum += v;
            else if (e.getKey().matches(item)) sum += v;
        }
        return sum;
    }

    /** 解析 {@code registryId} 或 {@code registryId@meta} 为 ItemKey；无效返回 null。 */
    public static ItemKey itemKeyForId(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            int at = s.lastIndexOf('@');
            if (at > 0) {
                int meta = Integer.parseInt(s.substring(at + 1));
                String reg = s.substring(0, at);
                return ItemKey.of(reg, meta, reg);
            }
            return ItemKey.of(s, 0, s);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
