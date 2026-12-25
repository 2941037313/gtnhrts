package com.gtnhrts.rts.bench;

import com.gtnhrts.rts.autocore.search.*;
import com.gtnhrts.rts.api.ui.SearchItem;
import java.util.*;

/** B4 real P076 search index: 10,000 synthetic items plus fluids/machines, mixed queries. */
public final class SearchBench {
    private SearchBench() { }
    private static final int ITEM_COUNT = 10_000;
    private static final List<String> QUERIES = List.of("plastic", "塑料", "sls", "ptfe", "pft", "poly",
            "steam", "fluid", "machine", "blast", "合金", "hl", "iron", "iron plate", "铁", "pl",
            "alloy 999", "item:100", "recipe", "plastic alloy", "聚四氟乙烯", "ptfe plate", "bronze", "tin",
            "chemical", "gear", "电路", "dl", "steel", "steam turbine", "alloy 42", "plastic 7331");

    private static PinyinInitialProvider pinyin() {
        Map<Character, Character> map = new LinkedHashMap<>();
        map.put('精', 'j'); map.put('炼', 'l'); map.put('塑', 's'); map.put('料', 'l'); map.put('聚', 'j');
        map.put('四', 's'); map.put('氟', 'f'); map.put('乙', 'y'); map.put('烯', 'x'); map.put('合', 'h');
        map.put('金', 'j'); map.put('铁', 't'); map.put('电', 'd'); map.put('路', 'l'); map.put('蒸', 'z');
        map.put('汽', 'q'); map.put('涡', 'w'); map.put('轮', 'l'); map.put('机', 'j'); map.put('器', 'q');
        map.put('板', 'b'); map.put('蓝', 'l'); map.put('图', 't'); map.put('青', 'q'); map.put('铜', 't');
        map.put('锡', 'x'); map.put('钢', 'g'); map.put('齿', 'c'); map.put('轮', 'l'); map.put('化', 'h');
        map.put('工', 'g'); return PinyinInitialProvider.of(map);
    }
    private static SearchIndex build() {
        List<SearchRecord> items = new ArrayList<>(ITEM_COUNT);
        for (int i = 0; i < ITEM_COUNT; i++) {
            String cn = (i % 3 == 0 ? "精炼塑料" : i % 3 == 1 ? "聚四氟乙烯合金" : "铁板") + i;
            String en = (i % 3 == 0 ? "Refined Plastic " : i % 3 == 1 ? "PTFE Alloy " : "Iron Plate ") + i;
            items.add(new SearchRecord("item", "bench:item:" + i, List.of(en, cn, (i % 2 == 0 ? "steam" : "plastic") + " series " + i),
                    "rts-bench", "icon:item" + (i % 64), "item"));
        }
        List<SearchRecord> fluids = new ArrayList<>();
        for (int i = 0; i < 64; i++) fluids.add(new SearchRecord("fluid", "bench:fluid:" + i,
                List.of((i % 2 == 0 ? "蒸汽 Steam " : "Polyethylene Fluid ") + i, (i % 2 == 0 ? "蒸汽" : "聚乙烯") + i),
                "rts-bench", "icon:fluid" + i, "fluid"));
        List<SearchRecord> machines = new ArrayList<>();
        for (int i = 0; i < 64; i++) machines.add(new SearchRecord("machine", "bench:machine:" + i,
                List.of((i % 2 == 0 ? "Electric Blast Furnace " : "Chemical Reactor ") + i + " 机器"), "rts-bench",
                "icon:machine" + i, "machine"));
        SearchIndexSource source = new SearchIndexSource() {
            @Override public List<SearchRecord> items() { return items; }
            @Override public List<SearchRecord> fluids() { return fluids; }
            @Override public List<SearchRecord> machines() { return machines; }
        };
        SearchIndex index = SearchIndexBuilder.build(142L, source, pinyin());
        if (index.size() < ITEM_COUNT) {
            throw new AssertionError("B4 search index build failed: " + index.diagnostics());
        }
        return index;
    }

    public static BenchmarkResult b4(int warmup, int measure, String env) {
        SearchIndex index = build();
        List<String> keys = index.search(QUERIES.get(0)).stream().map(SearchItem::key).toList();
        if (keys.isEmpty() || new HashSet<>(keys).size() != keys.size())
            throw new AssertionError("B4 query must hit unique keys");
        for (int r = 0; r < warmup; r++)
            for (String text : QUERIES) if (index.search(text) == null) throw new AssertionError("B4 null query result: " + text);
        List<Long> samples = new ArrayList<>();
        for (int r = 0; r < measure; r++) {
            for (String text : QUERIES) {
                long start = System.nanoTime();
                List<SearchItem> hits = index.search(text);
                samples.add(Math.max(0L, System.nanoTime() - start));
                Set<String> unique = new HashSet<>();
                for (SearchItem hit : hits) if (!unique.add(hit.key())) throw new AssertionError("B4 duplicate result: " + hit.key());
            }
        }
        if (!keys.equals(index.search(QUERIES.get(0)).stream().map(SearchItem::key).toList()))
            throw new AssertionError("B4 ordering changed");
        List<Long> sorted = new ArrayList<>(samples); Collections.sort(sorted);
        long p50 = BenchmarkResult.percentile(sorted, 50), p95 = BenchmarkResult.percentile(sorted, 95);
        return new BenchmarkResult(BenchmarkScenario.B4, warmup, samples, p50, p95, sorted.get(sorted.size() - 1),
                sorted.get(0), samples.size(),
                0L, true, "real P076 SearchIndexBuilder/SearchIndex; 10,000 items + 64 fluids + 64 machines; injected pinyin initials (not licensed full table); query-level samples=" + samples.size() + "; stable unique hit order");
    }
}
