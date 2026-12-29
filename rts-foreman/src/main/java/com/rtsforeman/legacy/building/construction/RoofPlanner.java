package com.rtsforeman.legacy.building.construction;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 顶棚（S2）铺设规划（纯逻辑，不依赖设备/Minecraft 运行时）。
 *
 * <p>在选区的 XZ 范围、指定高度 {@code roofY} 上铺满一层方块：</p>
 * <ul>
 *   <li>{@code roofY} 必须在选区 Y 范围内（{@code box.minY..box.maxY}）且在 0..255 内，否则整份计划无效；</li>
 *   <li>该层已有任何非空气方块的列一律跳过（{@link SkipReason#OCCUPIED}）——<b>绝不替换已有方块</b>；</li>
 *   <li>未加载 / 受保护 / 液体列跳过，并计入 warnings；</li>
 *   <li>顶棚是独立施工：<b>不会先整平</b>，也不需要设备；</li>
 *   <li>材料与整平共用「圆石 → 泥土 → 石头」默认顺序：指定材料无效时回退自动；自动时优先选库存足够的，
 *       都不够就选库存最多的那一种；</li>
 *   <li>{@link #isSupported} 判定某格是否已有相邻实心方块（史蒂夫右键放置需要支撑面）；
 *       施工时只对有支撑的格位加投影，已放好的方块会自然成为下一圈的支撑。</li>
 * </ul>
 */
public final class RoofPlanner {
    private RoofPlanner() {
    }

    /** 跳过一列的原因。 */
    public enum SkipReason {
        /** 区块未加载 / 无法查询。 */
        UNLOADED,
        /** 受保护（黑名单、专属产线、机器区准入不允许）。 */
        PROTECTED,
        /** 该格是液体（不覆盖液体，留给用户处理）。 */
        LIQUID,
        /** 该格已经有方块（视为已铺好，绝不替换）。 */
        OCCUPIED;

        public String label() {
            switch (this) {
                case UNLOADED:
                    return RtsI18n.zhEn("未加载", "unloaded");
                case PROTECTED:
                    return RtsI18n.zhEn("受保护", "protected");
                case LIQUID:
                    return RtsI18n.zhEn("液体", "liquid");
                case OCCUPIED:
                default:
                    return RtsI18n.zhEn("已有方块", "occupied");
            }
        }
    }

    /** 被跳过的一列（x,z + 原因）。 */
    public static final class SkippedColumn {
        public final int x;
        public final int z;
        public final SkipReason reason;

        public SkippedColumn(int x, int z, SkipReason reason) {
            this.x = x;
            this.z = z;
            this.reason = reason == null ? SkipReason.PROTECTED : reason;
        }

        @Override
        public String toString() {
            return "(" + x + "," + z + ":" + reason + ")";
        }
    }

    /** 顶棚计划快照（不可变）。 */
    public static final class Plan {
        public final AreaBox box;
        public final int roofY;
        /** 解析后的材料（即使无需铺设也会给出，供 UI 展示）。 */
        public final ItemKey item;
        public final int available;
        /** 是否可以按该高度施工（roofY 在选区 Y 范围与世界高度内）。 */
        public final boolean valid;
        /** 需要放置方块的格位（已跳过已有方块/受保护/液体/未加载的列），顺序稳定：x 升序、z 升序。 */
        public final List<BlockPos3> place;
        public final List<SkippedColumn> skipped;
        public final Map<SkipReason, Integer> skipCounts;
        /** 当前已有至少一个相邻实心支撑的待放格数（支撑前沿，会随施工推进变化）。 */
        public final int supported;
        public final List<String> warnings;

        private Plan(AreaBox box, int roofY, ItemKey item, int available, boolean valid,
                     List<BlockPos3> place, List<SkippedColumn> skipped, Map<SkipReason, Integer> skipCounts,
                     int supported, List<String> warnings) {
            this.box = box;
            this.roofY = roofY;
            this.item = item;
            this.available = Math.max(0, available);
            this.valid = valid;
            this.place = Collections.unmodifiableList(place);
            this.skipped = Collections.unmodifiableList(skipped);
            this.skipCounts = Collections.unmodifiableMap(skipCounts);
            this.supported = Math.max(0, supported);
            this.warnings = Collections.unmodifiableList(warnings);
        }

        /** 需要放置的方块数。 */
        public int needed() {
            return place.size();
        }

        /** 该高度是否可以施工（在选区 Y 范围内且在世界高度内）。 */
        public boolean isValid() {
            return valid;
        }

        public int skippedCount() {
            return skipped.size();
        }

        /** 被跳过的列中「真正挡住施工」的数量（不含已经铺好/已有方块的列）。 */
        public int blockedCount() {
            int n = 0;
            for (SkippedColumn s : skipped) {
                if (s != null && s.reason != SkipReason.OCCUPIED) n++;
            }
            return n;
        }

        public boolean needsWork() {
            return !place.isEmpty();
        }

        public boolean materialEnough() {
            return available >= place.size();
        }

        /** 全部跳过原因汇总（含已有方块），例如「未加载 1、已有方块 3」。 */
        public String skipSummary() {
            return summarize(skipCounts, false);
        }

        /** 只含真正挡住施工的原因（不含已有方块）。 */
        public String blockedSummary() {
            return summarize(skipCounts, true);
        }

        private static String summarize(Map<SkipReason, Integer> counts, boolean excludeOccupied) {
            if (counts == null || counts.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<SkipReason, Integer> e : counts.entrySet()) {
                if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
                if (excludeOccupied && e.getKey() == SkipReason.OCCUPIED) continue;
                if (sb.length() > 0) sb.append(RtsI18n.zhEn("、", ", "));
                sb.append(e.getKey().label()).append(' ').append(e.getValue());
            }
            return sb.toString();
        }

        /** 一行摘要（UI/日志可用）。 */
        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append(RtsI18n.zhEn("顶棚 y=", "Roof y=")).append(roofY);
            sb.append(RtsI18n.zhEn("；需铺 ", "; need ")).append(place.size())
                    .append(RtsI18n.zhEn(" 格", " block(s)"));
            if (!skipped.isEmpty()) {
                sb.append(RtsI18n.zhEn(" / 跳过 ", " / skipped ")).append(skipped.size())
                        .append(RtsI18n.zhEn(" 列（", " cols (")).append(skipSummary()).append("）");
            }
            sb.append(RtsI18n.zhEn("；材料：", "; material: ")).append(item.displayName)
                    .append(RtsI18n.zhEn("（库存 ", " (stock ")).append(available)
                    .append('/').append(place.size()).append("）");
            return sb.toString();
        }
    }

    /** 扫描结果（材料无关的部分）。 */
    private static final class Scan {
        boolean valid;
        final List<BlockPos3> place = new ArrayList<>();
        final List<SkippedColumn> skipped = new ArrayList<>();
        final Map<SkipReason, Integer> skipCounts = new EnumMap<>(SkipReason.class);
        final List<String> warnings = new ArrayList<>();
        int supported;
    }

    /**
     * 核心规划入口：按给定材料与库存数量生成顶棚计划。
     *
     * @param view         只读世界视图
     * @param box          选区快照（只取 XZ 范围与 Y 范围校验）
     * @param roofY        顶棚所在 Y（必须在选区 Y 范围内）
     * @param item         材料（非 null）
     * @param availableStock 该材料当前可用数量
     */
    public static Plan plan(BuildWorldView view, AreaBox box, int roofY, ItemKey item, int availableStock) {
        if (view == null || box == null) throw new IllegalArgumentException("view and box are required");
        if (item == null) throw new IllegalArgumentException("roof item is required");
        Scan scan = scan(view, box, roofY);
        List<String> warnings = new ArrayList<>(scan.warnings);
        int available = Math.max(0, availableStock);
        if (scan.place.size() > 0 && available < scan.place.size()) {
            warnings.add(RtsI18n.zhEnf("顶棚材料不足：需要 %d 个%s，当前可用 %d 个（可补足后重试）",
                    "Not enough roof material: need %d %s, available %d (restock and retry)",
                    scan.place.size(), item.displayName, available));
        }
        return build(box, roofY, item, available, scan, warnings);
    }

    /**
     * 便捷入口：给定「填材下拉」的字符串（空 = 自动）与库存表，自动选材后规划。
     * 选材规则与 {@link FlattenPlanner} 一致。
     */
    public static Plan plan(BuildWorldView view, AreaBox box, int roofY, String preferredItem,
                            Map<ItemKey, Integer> stock) {
        if (view == null || box == null) throw new IllegalArgumentException("view and box are required");
        Scan scan = scan(view, box, roofY);
        List<String> warnings = new ArrayList<>(scan.warnings);
        ItemKey item = resolveItem(preferredItem, stock, scan.place.size(), warnings);
        int available = FlattenPlanner.available(stock, item);
        if (scan.place.size() > 0 && available < scan.place.size()) {
            warnings.add(RtsI18n.zhEnf("顶棚材料不足：需要 %d 个%s，当前可用 %d 个（可补足后重试）",
                    "Not enough roof material: need %d %s, available %d (restock and retry)",
                    scan.place.size(), item.displayName, available));
        }
        return build(box, roofY, item, available, scan, warnings);
    }

    private static Plan build(AreaBox box, int roofY, ItemKey item, int available, Scan scan, List<String> warnings) {
        return new Plan(box, roofY, item, available, scan.valid, scan.place, scan.skipped,
                scan.skipCounts, scan.supported, warnings);
    }

    /** 自动/指定材料解析（与整平相同的默认顺序：圆石 → 泥土 → 石头）。 */
    public static ItemKey resolveItem(String preferredItem, Map<ItemKey, Integer> stock, int needed,
                                      List<String> warnings) {
        ItemKey explicit = null;
        String pref = preferredItem == null ? "" : preferredItem.trim();
        if (!pref.isEmpty()) {
            for (ItemKey def : FlattenPlanner.DEFAULT_FILL_ITEMS) {
                if (def.registryId.equalsIgnoreCase(pref)) {
                    explicit = def;
                    break;
                }
            }
            if (explicit == null && warnings != null) {
                warnings.add(RtsI18n.zhEnf("无法识别顶棚材料「%s」（仅支持圆石/泥土/石头），已改为自动选择",
                        "Unknown roof item '%s' (only cobblestone/dirt/stone are supported); using auto", pref));
            }
        }
        if (explicit != null) return explicit;
        ItemKey chosen = FlattenPlanner.DEFAULT_FILL_ITEMS.get(0);
        int bestAvail = -1;
        for (ItemKey candidate : FlattenPlanner.DEFAULT_FILL_ITEMS) {
            int avail = FlattenPlanner.available(stock, candidate);
            if (avail >= needed) {
                chosen = candidate;
                break;
            }
            if (avail > bestAvail) {
                bestAvail = avail;
                chosen = candidate;
            }
        }
        return chosen;
    }

    private static Scan scan(BuildWorldView view, AreaBox box, int roofY) {
        Scan s = new Scan();
        if (roofY < 0 || roofY > 255) {
            s.valid = false;
            s.warnings.add(RtsI18n.zhEnf("顶棚高度 y=%d 超出世界高度范围（0..255）",
                    "Roof height y=%d is outside the world height range (0..255)", roofY));
            return s;
        }
        if (roofY < box.minY || roofY > box.maxY) {
            s.valid = false;
            s.warnings.add(RtsI18n.zhEnf("顶棚高度 y=%d 不在选区 Y 范围内（%d..%d）：请把选区高度扩到该层，或改用选区内的 y",
                    "Roof height y=%d is outside the area Y range (%d..%d): extend the area up to that layer or pick a y inside the area",
                    roofY, box.minY, box.maxY));
            return s;
        }
        s.valid = true;
        for (int x = box.minX; x <= box.maxX; x++) {
            for (int z = box.minZ; z <= box.maxZ; z++) {
                if (!view.isLoaded(x, roofY, z)) {
                    skip(s, x, z, SkipReason.UNLOADED);
                    continue;
                }
                if (!view.isAir(x, roofY, z)) {
                    // 绝不替换已有方块：不管它是实心、覆盖物还是液体，一律跳过。
                    skip(s, x, z, view.isLiquid(x, roofY, z) ? SkipReason.LIQUID : SkipReason.OCCUPIED);
                    continue;
                }
                if (view.isProtected(x, roofY, z)) {
                    skip(s, x, z, SkipReason.PROTECTED);
                    continue;
                }
                s.place.add(new BlockPos3(x, roofY, z));
            }
        }
        for (BlockPos3 pos : s.place) {
            if (isSupported(view, pos)) s.supported++;
        }
        int blocked = s.skipped.size() - count(s.skipCounts, SkipReason.OCCUPIED);
        if (blocked > 0) {
            s.warnings.add(RtsI18n.zhEnf("顶棚有 %d 列被跳过（%s）",
                    "%d roof column(s) skipped (%s)", blocked, blockedSummary(s.skipCounts)));
        }
        if (!s.place.isEmpty() && s.supported == 0) {
            s.warnings.add(RtsI18n.zhEn("顶棚层目前没有可起头的格位：方块需要相邻实心支撑（请沿墙、柱子或地形起头，或降低顶棚高度）",
                    "No roof cell can be started right now: blocks need adjacent solid support (start along walls, pillars or terrain, or lower the roof)"));
        }
        return s;
    }

    private static void skip(Scan s, int x, int z, SkipReason reason) {
        s.skipped.add(new SkippedColumn(x, z, reason));
        s.skipCounts.merge(reason, 1, Integer::sum);
    }

    private static int count(Map<SkipReason, Integer> counts, SkipReason reason) {
        Integer v = counts.get(reason);
        return v == null ? 0 : v;
    }

    private static String blockedSummary(Map<SkipReason, Integer> counts) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<SkipReason, Integer> e : counts.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (e.getKey() == SkipReason.OCCUPIED) continue;
            if (sb.length() > 0) sb.append(RtsI18n.zhEn("、", ", "));
            sb.append(e.getKey().label()).append(' ').append(e.getValue());
        }
        return sb.toString();
    }

    private static final ForgeDirection[] SUPPORT_DIRECTIONS = {
            ForgeDirection.DOWN, ForgeDirection.UP, ForgeDirection.NORTH,
            ForgeDirection.SOUTH, ForgeDirection.WEST, ForgeDirection.EAST
    };

    /** 默认顶棚高度：选区顶层（也用于 UI 留空时的默认值）。 */
    public static int defaultRoofY(AreaBox box) {
        return box == null ? 0 : box.maxY;
    }

    /**
     * 该格是否有相邻实心方块支撑（与投影链的右键放置支撑判定同义）。
     * 注意：这是「现在」的支撑，铺好的顶棚方块会成为相邻格的支撑。
     */
    public static boolean isSupported(BuildWorldView view, BlockPos3 pos) {
        if (view == null || pos == null) return false;
        for (ForgeDirection dir : SUPPORT_DIRECTIONS) {
            int nx = pos.x + dir.offsetX;
            int ny = pos.y + dir.offsetY;
            int nz = pos.z + dir.offsetZ;
            if (ny < 0 || ny > 255) continue;
            if (view.isSolidSupport(nx, ny, nz)) return true;
        }
        return false;
    }

    /**
     * 从「仍需铺设」的格位中挑出当前有相邻支撑的下一批（最多 {@code limit} 个，保持原顺序）。
     * 没有可起头格位时返回空列表；施工方据此给出清晰失败原因。
     */
    public static List<BlockPos3> supportedBatch(BuildWorldView view, List<BlockPos3> needed, int limit) {
        List<BlockPos3> out = new ArrayList<>();
        if (needed == null || limit <= 0) return out;
        for (BlockPos3 pos : needed) {
            if (out.size() >= limit) break;
            if (pos != null && isSupported(view, pos)) out.add(pos);
        }
        return out;
    }
}
