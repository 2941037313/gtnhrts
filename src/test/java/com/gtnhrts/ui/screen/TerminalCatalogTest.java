package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.ui.screen.TerminalCatalog.*;
import static org.junit.jupiter.api.Assertions.*;

class TerminalCatalogTest {
    @Test void restoresFilterAndSortByStableNameAndHandlesOlderConfigs() {
        for (Filter filter : Filter.values()) assertSame(filter, preference(filter.name(), Filter.ALL));
        for (Sort sort : Sort.values()) assertSame(sort, preference(sort.name(), Sort.COUNT));
        assertSame(Filter.FLUIDS, preference("fluids", Filter.ALL));
        assertSame(Filter.ALL, preference("removed", Filter.ALL));
        assertSame(Sort.COUNT, preference(null, Sort.COUNT));
    }

    private final ItemKey iron = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
    private final ItemKey circuit = ItemKey.of("gt:circuit", 0, "电路");
    private final ItemKey water = ItemKey.fluid("water", "水");
    private final Map<ItemKey,Integer> stock = Map.of(iron, 52, water, 4000);
    private final Map<String,ItemKey> patterns = Map.of(iron.canonicalKey(), iron, circuit.canonicalKey(), circuit);

    @Test void queueRowsUseOneMultiplierForItemsAndUnitsForLiquids() {
        assertEquals("×1", HomeStatus.queueCount(iron, 1));
        assertEquals("×130", HomeStatus.queueCount(iron, 130));
        assertEquals("×99999", HomeStatus.queueCount(iron, 99_999));
        assertEquals("×100K", HomeStatus.queueCount(iron, 100_000));
        assertEquals("×1.2M", HomeStatus.queueCount(iron, 1_200_000));
        assertEquals("144 L", HomeStatus.queueCount(water, 144));
        assertEquals("100kL", HomeStatus.queueCount(water, 100_000));
        assertEquals("1.2ML", HomeStatus.queueCount(ItemKey.smelteryFluid("iron"), 1_200_000));
    }

    @Test void mergesSlotsWithoutDoubleCounting() {
        var rows = rows(stock, patterns, List.of(iron, circuit), "", Filter.ALL, Sort.COUNT);
        assertEquals(List.of(new Row(water, 4000, false), new Row(iron, 52, true), new Row(circuit, 0, true)), rows);
        assertEquals(2, rows(stock, patterns, List.of(), "", Filter.PATTERNS, Sort.MOD).size());
        assertEquals(2, rows(stock, patterns, List.of(), "", Filter.STOCK, Sort.NAME).size());
        assertEquals(1, rows(stock, patterns, List.of(), "", Filter.FLUIDS, Sort.COUNT).size());
    }

    @Test void filterSearchAndLargeInventory() {
        assertEquals(iron, rows(stock, patterns, List.of(), "铁", Filter.STOCK, Sort.COUNT).get(0).key());
        assertEquals(circuit, rows(stock, patterns, List.of(), "CIRCUIT", Filter.ALL, Sort.MOD).get(0).key());
        assertTrue(rows(stock, patterns, List.of(), "电路", Filter.STOCK, Sort.COUNT).isEmpty());
        var grid = Grid.fit(482, 202);
        assertTrue(grid.rows(500) > grid.visible());
        assertEquals(1, grid.rows(grid.columns()));
        assertEquals(2, grid.rows(grid.columns() + 1));
        assertTrue(grid.pitch() * grid.columns() <= 482);
        assertTrue(grid.pitch() * grid.visible() <= 202);
    }

    @Test void pinyinWorksWithoutRecipeHitsAndKeepsFilters() {
        for (String q : List.of("tieding", "TD", "tie d", "tied", "铁ding", "铁锭", "iron_ingot")) {
            assertEquals(List.of(new Row(iron, 52, true)),
                    rows(stock, patterns, List.of(), q, Filter.STOCK, Sort.COUNT), q);
        }
        assertEquals(List.of(new Row(circuit, 0, true)),
                rows(stock, patterns, List.of(), "dl", Filter.PATTERNS, Sort.NAME));
        assertTrue(rows(stock, patterns, List.of(), "dianlu", Filter.STOCK, Sort.COUNT).isEmpty());
        assertEquals(List.of(new Row(water, 4000, false)),
                rows(stock, patterns, List.of(), "shui", Filter.FLUIDS, Sort.MOD));
    }

    @Test void resizingDoesNotDivideByZeroOrExposeInvisibleSlots() {
        for (int width = 0; width < 96; width++) {
            var grid = Grid.fit(width, 0);
            assertTrue(grid.pitch() > 0);
            assertTrue(grid.columns() > 0);
            assertEquals(0, grid.visible());
        }
        assertEquals(0, Grid.fit(342, InventoryLayout.PREFERRED_PITCH - 1).visible());
        assertEquals(1, Grid.fit(342, InventoryLayout.PREFERRED_PITCH).visible());
    }

    @Test void neverRoundsStockUp() {
        assertEquals("1.2M", badge(iron, 1200000));
        assertEquals("18L", badge(water, 18));
        assertEquals("1kL", badge(water, 1000));
        assertEquals("16kL", badge(water, 16000));
        assertEquals("1.2kL", badge(water, 1200));
        assertEquals("1.9kL", badge(water, 1999));
        assertEquals("1.9k", badge(water, 1999, 20));
        assertEquals("2GL", badge(water, 2000000000));
        assertEquals("2B", badge(iron, 2000000000, 20));
        assertEquals("999", compact(999));
        assertEquals("1.2K", compact(1299));
        assertEquals("999K", compact(999999));
        assertEquals("2B", compact(2000000000));
    }

    @Test void typeAndAvailabilityCanBeCombinedAndSearchFiltersTheModFirst() {
        assertEquals(List.of(Filter.ALL, Filter.ITEMS, Filter.FLUIDS, Filter.PATTERNS), TABS);
        assertEquals(List.of(new Row(iron, 52, true)),
                rows(stock, patterns, List.of(), "", Filter.ITEMS, Sort.COUNT, true, false));
        assertEquals(List.of(new Row(water, 4000, false)),
                rows(stock, patterns, List.of(), "", Filter.FLUIDS, Sort.COUNT, true, false));
        assertEquals(List.of(new Row(iron, 52, true)),
                rows(stock, patterns, List.of(), "", Filter.PATTERNS, Sort.COUNT, true, false));
        assertEquals(iron, rows(stock, patterns, List.of(), "@MineCraft tieding", Filter.ALL, Sort.NAME).get(0).key());
        assertTrue(rows(stock, patterns, List.of(iron), "@gt", Filter.STOCK, Sort.COUNT).isEmpty());
        assertEquals(circuit, rows(stock, patterns, List.of(), "@gt dl", Filter.ITEMS, Sort.NAME).get(0).key());
    }

    @Test void defaultGridIsRoomyAndOtherDensitiesStayAvailable() {
        assertEquals(new Grid(24, 15, 24), Grid.fit(600, 360));
        assertEquals(new Grid(26, 16, 22), Grid.fit(600, 360, UiDensity.STANDARD.slot));
        assertEquals(new Grid(29, 18, 20), Grid.fit(600, 360, UiDensity.COMPACT.slot));
    }

    @Test void searchPresetsAreCumulativeAndReversible() {
        assertFalse(SearchMode.NORMAL.autoFocus());
        assertTrue(SearchMode.FOCUS.autoFocus());
        assertFalse(SearchMode.FOCUS.remember());
        assertTrue(SearchMode.REMEMBER.remember());
        assertTrue(SearchMode.NEI.autoFocus());
        assertTrue(SearchMode.NEI.remember());
        assertEquals(SearchMode.NORMAL, SearchMode.NEI.next(1));
        for (var mode : SearchMode.values()) assertEquals(mode, mode.next(1).next(-1));
    }
}
