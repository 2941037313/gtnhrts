package com.rtsforeman.legacy.ui.screen;

import com.rtsforeman.legacy.ai.AiToolSchema;
import com.rtsforeman.legacy.production.recipe.ItemKey;

import java.util.*;

/** 数量只来自可读仓库。样板和搜索命中可以补充没有库存的条目。 */
final class TerminalCatalog {
    enum Filter { ALL, STOCK, PATTERNS, FLUIDS }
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
            int usable = Math.max(1, width - 8);
            int columns = Math.max(1, usable / 38);
            int pitch = Math.min(44, usable / columns);
            return new Grid(columns, Math.max(0, height / pitch), pitch);
        }
        int rows(int size) { return (size + columns - 1) / columns; }
    }

    static boolean fluid(ItemKey key) { return key.isFluid() || key.isSmelteryFluid(); }

    static String compact(int count) {
        if (count < 1000) return Integer.toString(count);
        int divisor = count >= 1000000000 ? 1000000000 : count >= 1000000 ? 1000000 : 1000;
        int whole = count / divisor, tenth = count % divisor / (divisor / 10);
        return whole + (whole < 10 && tenth > 0 ? "." + tenth : "")
                + (divisor == 1000 ? "K" : divisor == 1000000 ? "M" : "B");
    }

    static List<Row> rows(Map<ItemKey, Integer> stock, Map<String, ItemKey> patterns, List<ItemKey> found,
                          String query, Filter filter, Sort sort) {
        String q = AiToolSchema.normalizeSearchText(query);
        String[] tokens = q.indexOf(' ') >= 0 ? q.split("\\s+") : null;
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
            if (filter == Filter.STOCK && n <= 0 || filter == Filter.PATTERNS && !pattern
                    || filter == Filter.FLUIDS && !fluid(key)) continue;
            // 配方搜索只返回前 100 条，库存、流体和样板必须独立匹配。
            if (!q.isEmpty() && !matches.contains(id)
                    && AiToolSchema.scorePreNormalizedItemSearchMatch(q, tokens,
                    AiToolSchema.normalizeSearchText(key.displayName), key.registryId.toLowerCase(Locale.ROOT),
                    id.toLowerCase(Locale.ROOT), pattern, n) <= 0) continue;
            result.add(new Row(key, n, pattern));
        }
        Comparator<Row> name = Comparator.comparing(row -> row.key.displayName, String.CASE_INSENSITIVE_ORDER);
        Comparator<Row> order = switch (sort) {
            case COUNT -> Comparator.comparingInt(Row::count).reversed()
                    .thenComparing(row -> !row.pattern).thenComparing(name);
            case NAME -> name;
            case MOD -> Comparator.<Row, String>comparing(row -> {
                String id = row.key.registryId;
                int colon = id.indexOf(':');
                return colon < 0 ? id : id.substring(0, colon);
            }).thenComparing(name);
        };
        result.sort(order.thenComparing(row -> row.key.canonicalKey()));
        return result;
    }
}
