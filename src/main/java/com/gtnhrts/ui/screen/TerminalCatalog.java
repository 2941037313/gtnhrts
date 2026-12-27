package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.api.ui.InventoryQuery;
import com.gtnhrts.production.recipe.ItemKey;

import java.util.*;

/** 数量只来自可读仓库。样板和搜索命中可以补充没有库存的条目。 */
final class TerminalCatalog {
    // STOCK retains its old configuration key. It is a separate switch in the current UI.
    enum Filter {
        ALL("全部", "All"), ITEMS("物品", "Items"), FLUIDS("流体", "Fluids"),
        PATTERNS("样板", "Patterns"), STOCK("只看仓库里有的", "In stock only");
        private final String chinese, english;
        Filter(String chinese, String english) { this.chinese = chinese; this.english = english; }
        String label() { return RtsI18n.zhEn(chinese, english); }
    }
    static final List<Filter> TABS = List.of(Filter.ALL, Filter.ITEMS, Filter.FLUIDS, Filter.PATTERNS);
    enum SearchMode {
        NORMAL, FOCUS, REMEMBER, NEI;
        boolean autoFocus() { return this != NORMAL; }
        boolean remember() { return this == REMEMBER || this == NEI; }
        SearchMode next(int delta) { return values()[Math.floorMod(ordinal() + delta, values().length)]; }
        String label() {
            return switch (this) {
                case NORMAL -> RtsI18n.zhEn("普通搜索", "Normal search");
                case FOCUS -> RtsI18n.zhEn("打开库存就能打字", "Focus search on open");
                case REMEMBER -> RtsI18n.zhEn("保留上次搜索", "Remember search");
                case NEI -> RtsI18n.zhEn("与 NEI 同步搜索", "Sync search with NEI");
            };
        }
    }
    enum Sort { COUNT, NAME, MOD }

    static <E extends Enum<E>> E preference(String saved, E fallback) {
        for (E option : fallback.getDeclaringClass().getEnumConstants()) {
            if (option.name().equalsIgnoreCase(saved)) return option;
        }
        return fallback;
    }

    record Row(ItemKey key, int count, boolean pattern) {}
    record Grid(int columns, int visible, int pitch) {
        static Grid fit(int width, int height) {
            return fit(width, height, InventoryLayout.PREFERRED_PITCH);
        }

        static Grid fit(int width, int height, int slot) {
            int usable = Math.max(1, width - InventoryLayout.SCROLLBAR);
            // Leave spare pixels in the margin. The grid never stretches to fill a short result set.
            int pitch = Math.max(InventoryLayout.MIN_GRID_PITCH, Math.min(InventoryLayout.MAX_PITCH, slot));
            int columns = Math.max(1, usable / pitch);
            return new Grid(columns, Math.max(0, height / pitch), pitch);
        }
        int rows(int size) { return size <= 0 ? 0 : 1 + (size - 1) / columns; }
    }

    static boolean fluid(ItemKey key) { return key.isFluid() || key.isSmelteryFluid(); }

    static String badge(ItemKey item, int count) {
        return badge(item, count, InventoryLayout.PREFERRED_PITCH);
    }

    static String badge(ItemKey item, int count, int pitch) {
        String amount = compact(count);
        if (item == null || !fluid(item)) return amount;
        return amount.replace('K', 'k').replace('B', 'G') + (pitch < 22 ? "" : "L");
    }

    static String compact(int count) {
        if (count < 1000) return Integer.toString(count);
        int divisor = count >= 1000000000 ? 1000000000 : count >= 1000000 ? 1000000 : 1000;
        int whole = count / divisor, tenth = count % divisor / (divisor / 10);
        return whole + (whole < 10 && tenth > 0 ? "." + tenth : "")
                + (divisor == 1000 ? "K" : divisor == 1000000 ? "M" : "B");
    }

    static List<Row> rows(Map<ItemKey, Integer> stock, Map<String, ItemKey> patterns, List<ItemKey> found,
                          String query, Filter filter, Sort sort) {
        return rows(stock, patterns, found, query, filter, sort, false, false);
    }

    static List<Row> rows(Map<ItemKey, Integer> stock, Map<String, ItemKey> patterns, List<ItemKey> found,
                          String query, Filter filter, Sort sort, boolean stockOnly, boolean reverse) {
        var search = InventoryQuery.parse(query);
        Map<String, ItemKey> keys = new LinkedHashMap<>();
        stock.keySet().forEach(k -> keys.put(k.canonicalKey(), k));
        patterns.forEach(keys::putIfAbsent);
        Set<String> matches = new HashSet<>();
        for (ItemKey key : found) {
            matches.add(key.canonicalKey());
            keys.putIfAbsent(key.canonicalKey(), key);
        }
        List<Row> result = new ArrayList<>();
        for (ItemKey key : keys.values()) {
            String id = key.canonicalKey();
            int n = stock.getOrDefault(key, 0);
            boolean pattern = patterns.containsKey(id);
            if ((stockOnly || filter == Filter.STOCK) && n <= 0 || filter == Filter.PATTERNS && !pattern
                    || filter == Filter.ITEMS && fluid(key) || filter == Filter.FLUIDS && !fluid(key)) continue;
            // 配方搜索只返回前 100 条，库存、流体和样板必须独立匹配。
            if (!search.acceptsMod(key) || !matches.contains(id) && !search.matches(key, pattern, n)) continue;
            result.add(new Row(key, n, pattern));
        }
        Comparator<Row> name = Comparator.comparing(row -> row.key.displayName, String.CASE_INSENSITIVE_ORDER);
        Comparator<Row> order = switch (sort) {
            case COUNT -> Comparator.comparingInt(Row::count).reversed()
                    .thenComparing(row -> !row.pattern).thenComparing(name);
            case NAME -> name;
            case MOD -> Comparator.<Row, String>comparing(row -> InventoryQuery.owner(row.key),
                    String.CASE_INSENSITIVE_ORDER).thenComparing(name);
        };
        if (reverse) order = order.reversed();
        result.sort(order.thenComparing(row -> row.key.canonicalKey()));
        return result;
    }
}
