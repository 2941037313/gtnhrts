package com.gtnhrts.rts.test.autocore.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.SearchItem;
import com.gtnhrts.rts.autocore.search.PinyinInitialProvider;
import com.gtnhrts.rts.autocore.search.SearchDiagnostic;
import com.gtnhrts.rts.autocore.search.SearchIndex;
import com.gtnhrts.rts.autocore.search.SearchIndexBuilder;
import com.gtnhrts.rts.autocore.search.SearchIndexSource;
import com.gtnhrts.rts.autocore.search.SearchIndexStatus;
import com.gtnhrts.rts.autocore.search.SearchQuery;
import com.gtnhrts.rts.autocore.search.SearchRecord;
import com.gtnhrts.rts.autocore.search.SearchTokenizer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class SearchIndexTest {

    private static SearchRecord item(String key, String... names) {
        return new SearchRecord("item", key, List.of(names), "gtnh", "icon:" + key, "item");
    }

    private static SearchIndexSource source(List<SearchRecord> items, List<SearchRecord> fluids,
            List<SearchRecord> machines, List<SearchRecord> recipes) {
        return new SearchIndexSource() {
            @Override public List<SearchRecord> items() { return items; }
            @Override public List<SearchRecord> fluids() { return fluids; }
            @Override public List<SearchRecord> machines() { return machines; }
            @Override public List<SearchRecord> recipes() { return recipes; }
        };
    }

    private static List<SearchRecord> basicItems() {
        return List.of(
                item("minecraft:iron_ingot", "Iron Ingot", "铁锭"),
                item("minecraft:iron_ore", "Iron Ore", "铁矿石"),
                item("minecraft:gold_ingot", "Gold Ingot", "金锭"),
                item("minecraft:iron_ingot", "Iron Bar", "铁锭"), // duplicate object, extra alias
                item("gt:iron_plate", "Iron Plate", "铁板"),
                item("gt:iron_plate", "Iron Plate", "铁板"));
    }

    @Test
    void tokenizerHandlesChineseEnglishRegistryAndBounds() {
        assertEquals("Iron Ingot", SearchTokenizer.display("  Iron\t\n Ingot  "));
        assertEquals("iron ingot", SearchTokenizer.normalize(" Iron  Ingot "));
        assertEquals(List.of("minecraft", "iron", "ingot"), SearchTokenizer.tokens("Minecraft:Iron_Ingot"));
        assertEquals(List.of("铁锭"), SearchTokenizer.tokens("铁锭"));
        assertEquals(List.of("iron_ingot", "ironingot", "iron", "ingot"), SearchTokenizer.forms("Iron_Ingot"));
        assertEquals(List.of("铁锭"), SearchTokenizer.forms("铁锭"));
        assertEquals(SearchQuery.DEFAULT_LIMIT, SearchQuery.of("iron").limit());
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.of("x".repeat(129)));
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.of("iron").limited(201));
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.of("iron").limited(0));
        assertThrows(IllegalArgumentException.class, () -> new SearchQuery("x", Set.of("bogus"), 10, null, null));
        assertEquals(null, new SearchQuery("x", Set.of(), 10, " ", " ").modFilter());
        assertThrows(IllegalArgumentException.class, () -> new SearchRecord("bogus", "k", List.of("x"), "m", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new SearchRecord("item", "k", List.of(" "), "m", "", ""));
    }

    @Test
    void buildMergesAliasesDeduplicatesAndSortsDeterministically() {
        SearchIndex index = SearchIndexBuilder.build(3L, source(basicItems(),
                List.of(new SearchRecord("fluid", "fluid:steam", List.of("Steam", "蒸汽"), "gtnh", "", "fluid")),
                List.of(new SearchRecord("machine", "machine:ebf", List.of("Electric Blast Furnace", "电弧炉"),
                        "gtnh", "", "machine")),
                List.of(new SearchRecord("recipe", "recipe:iron-plate", List.of("Iron Plate Recipe", "铁板公式"),
                        "gtnh", "", "recipe"))));
        assertEquals(3L, index.revision());
        assertEquals(SearchIndexStatus.READY, index.status());
        assertEquals(7, index.size(), "6 item aliases collapse to 4 objects + 3 other kinds");
        assertTrue(index.diagnostics().isEmpty());

        List<SearchItem> iron = index.search(SearchQuery.of("Iron"));
        assertEquals(List.of("gt:iron_plate", "minecraft:iron_ingot", "minecraft:iron_ore",
                        "recipe:iron-plate"),
                iron.stream().map(SearchItem::key).toList());
        SearchItem ingot = iron.stream().filter(item -> item.key().equals("minecraft:iron_ingot")).findFirst().orElseThrow();
        assertTrue(ingot.names().contains("Iron Ingot"));
        assertTrue(ingot.names().contains("Iron Bar"));
        assertTrue(ingot.names().contains("铁锭"));
        assertTrue(ingot.names().contains("minecraft:iron_ingot"));
        assertEquals("item", ingot.kind());
        assertEquals("gtnh", ingot.modId());
        assertEquals("icon:minecraft:iron_ingot", ingot.iconKey());
        assertEquals(1, index.search(SearchQuery.of("iron ingot")).stream()
                .filter(item -> item.key().equals("minecraft:iron_ingot")).count());
        assertEquals(4, index.search(SearchQuery.of("铁")).size());
        assertTrue(index.search(SearchQuery.of("铁锭")).stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")));
        assertTrue(index.search(SearchQuery.of("minecraft:iron_ingot")).stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")));
        assertTrue(index.search(SearchQuery.of("ingot")).stream().allMatch(item -> item.score() > 0));
        assertEquals(index.search(SearchQuery.of("Iron")).stream().map(SearchItem::key).toList(),
                index.search(SearchQuery.of("Iron")).stream().map(SearchItem::key).toList());
    }

    @Test
    void scoringKindsModExactKeyLimitAndFuzzyAreStable() {
        SearchIndex index = SearchIndexBuilder.build(1L, source(basicItems(), List.of(), List.of(
                new SearchRecord("machine", "machine:iron", List.of("Iron"), "other", "", "machine")), List.of()));
        SearchQuery exact = new SearchQuery("", Set.of(), 50, "minecraft:iron_ore", null);
        List<SearchItem> exactHit = index.search(exact);
        assertEquals(1, exactHit.size());
        assertEquals(1000.0d, exactHit.get(0).score());
        assertEquals("minecraft:iron_ore", exactHit.get(0).key());
        assertEquals(List.of("item"), index.search(new SearchQuery("iron", Set.of("item"), 50, null, null))
                .stream().map(SearchItem::kind).distinct().toList());
        assertEquals(1, index.search(new SearchQuery("iron", Set.of(), 50, null, "other")).size());
        assertEquals("machine:iron", index.search(new SearchQuery("iron", Set.of(), 50, null, "other")).get(0).key());
        assertEquals(1, index.search(SearchQuery.of("iron").limited(1)).size());
        List<SearchItem> iron = index.search(SearchQuery.of("iron"));
        assertTrue(iron.stream().allMatch(item -> item.key().startsWith("minecraft:iron") || item.key().startsWith("gt:iron")
                || item.key().equals("machine:iron")));
        SearchIndex tie = SearchIndexBuilder.build(1L, source(List.of(
                new SearchRecord("item", "b", List.of("same"), "m", "", ""),
                new SearchRecord("item", "a", List.of("same"), "m", "", "")), List.of(), List.of(), List.of()));
        assertEquals(List.of("a", "b"), tie.search(SearchQuery.of("same")).stream().map(SearchItem::key).toList());
        assertTrue(index.search(SearchQuery.of("irngt")).stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")),
                "subsequence fuzzy match");
        assertTrue(index.search(SearchQuery.of("")).isEmpty());
        assertTrue(index.search(SearchQuery.of("zzzz-not-present")).isEmpty());
    }

    @Test
    void optionalPinyinInitialsWorkWhenTrustedDataSuppliedAndNeverFabricatedByDefault() {
        Map<Character, Character> initials = new LinkedHashMap<>();
        initials.put('铁', 't'); initials.put('锭', 'd'); initials.put('矿', 'k'); initials.put('石', 's');
        PinyinInitialProvider provider = PinyinInitialProvider.of(initials);
        SearchIndexSource source = source(List.of(item("minecraft:iron_ingot", "Iron Ingot", "铁锭"),
                item("minecraft:iron_ore", "Iron Ore", "铁矿石")), List.of(), List.of(), List.of());
        SearchIndex defaultIndex = SearchIndexBuilder.build(1L, source);
        assertFalse(defaultIndex.search(SearchQuery.of("td")).stream().anyMatch(i -> i.key().equals("minecraft:iron_ingot")),
                "EMPTY provider must not pretend pinyin exists");
        SearchIndex pinyinIndex = SearchIndexBuilder.build(1L, source, provider);
        List<SearchItem> initialsHit = pinyinIndex.search(SearchQuery.of("td"));
        assertTrue(initialsHit.stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")));
        assertTrue(initialsHit.get(0).names().contains("td"));
        assertTrue(pinyinIndex.search(SearchQuery.of("t")).stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")));
        assertTrue(pinyinIndex.search(SearchQuery.of("铁")).stream().anyMatch(item -> item.key().equals("minecraft:iron_ingot")));

        SearchIndex failedProvider = SearchIndexBuilder.build(2L, source, text -> {
            throw new IllegalStateException("provider unavailable");
        });
        assertEquals(SearchIndexStatus.READY, failedProvider.status());
        assertTrue(failedProvider.diagnostics().stream().anyMatch(d -> d.code().equals(SearchDiagnostic.CODE_PINYIN_UNAVAILABLE)));
        assertTrue(failedProvider.search(SearchQuery.of("Iron")).stream().anyMatch(i -> i.key().equals("minecraft:iron_ingot")));
    }

    @Test
    void buildingAndFailedSnapshotsNeverLookLikeEmptySearchResults() {
        SearchIndex building = SearchIndex.building(4L);
        assertEquals(SearchIndexStatus.BUILDING, building.status());
        assertTrue(building.search(SearchQuery.of("iron")).isEmpty());
        assertEquals(SearchDiagnostic.CODE_BUILDING, building.diagnostics().get(0).code());
        assertEquals("rts.automation.search.diag.building", building.diagnostics().get(0).messageKey());
        SearchIndex failed = SearchIndex.failed(5L, List.of());
        assertEquals(SearchIndexStatus.FAILED, failed.status());
        assertTrue(failed.search(SearchQuery.of("iron")).isEmpty());
        assertEquals(SearchDiagnostic.CODE_BUILD_FAILED, failed.diagnostics().get(0).code());
    }

    @Test
    void sourceFailureSkipsKindAndIncrementalReplacesOnlyChangedKinds() {
        List<SearchRecord> items = new java.util.ArrayList<>(basicItems());
        SearchIndexSource unstable = new SearchIndexSource() {
            @Override public List<SearchRecord> items() { return items; }
            @Override public List<SearchRecord> fluids() { throw new IllegalStateException("fluid registry absent"); }
            @Override public List<SearchRecord> machines() {
                return List.of(new SearchRecord("machine", "machine:ebf", List.of("Electric Blast Furnace"), "gtnh", "", "machine"));
            }
        };
        SearchIndex first = SearchIndexBuilder.build(10L, unstable);
        assertEquals(SearchIndexStatus.READY, first.status());
        assertTrue(first.diagnostics().stream().anyMatch(d -> d.code().equals(SearchDiagnostic.CODE_SOURCE_SKIPPED)
                && d.detail().equals("source:fluid")));
        assertEquals(5, first.size());
        assertTrue(first.search(SearchQuery.of("Electric")).stream().anyMatch(i -> i.key().equals("machine:ebf")));

        items.removeIf(record -> record.key().equals("minecraft:iron_ore"));
        items.add(new SearchRecord("item", "gt:bronze_ingot", List.of("Bronze Ingot", "青铜锭"), "gtnh", "", "item"));
        SearchIndex second = SearchIndexBuilder.incremental(first, 11L, unstable, Set.of("item"),
                PinyinInitialProvider.EMPTY);
        assertEquals(11L, second.revision());
        assertTrue(second.search(SearchQuery.of("bronze")).stream().anyMatch(i -> i.key().equals("gt:bronze_ingot")));
        assertTrue(second.search(SearchQuery.of("Electric")).stream().anyMatch(i -> i.key().equals("machine:ebf")),
                "unchanged kind retained from previous snapshot");
        assertTrue(second.search(SearchQuery.of("iron_ore")).isEmpty());
        assertEquals(5, first.size(), "previous snapshot immutable");
        assertThrows(IllegalArgumentException.class, () -> SearchIndexBuilder.incremental(first, 10L, unstable,
                Set.of("item"), PinyinInitialProvider.EMPTY));
        assertThrows(IllegalArgumentException.class, () -> SearchIndexBuilder.incremental(first, 12L, unstable,
                Set.of("bogus"), PinyinInitialProvider.EMPTY));
    }
}
