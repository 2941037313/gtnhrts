package com.gtnhrts.ui.screen;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.screen.StorageContents.Status;
import com.gtnhrts.world.StationRegistry.StorageDetails;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageContentsTest {
    private static final ItemKey WATER = ItemKey.fluid("water", "水");
    private static final ItemKey BUCKET = ItemKey.of("minecraft:water_bucket");

    private static void check(StorageDetails details, Status expected, boolean tank) {
        var status = Status.of(details);
        assertEquals(expected, status, details::toString);
        assertEquals(tank, StorageContents.preview(details) != null, details::toString);
        assertEquals(tank, StorageContents.singleFluid(List.copyOf(details.contents().entrySet()), status),
                details::toString);
    }

    @Test
    void onlyAConfirmedEmptyReadingShowsAnEmptyContainer() {
        check(new StorageDetails(Map.of(), false, false, false, false), Status.UNCHECKED, false);
        check(new StorageDetails(Map.of(), true, false, false, false), Status.EMPTY, false);
        check(new StorageDetails(Map.of(), false, false, false, true), Status.UNCHECKED, false);
        check(new StorageDetails(Map.of(), false, true, false, false), Status.RESTRICTED, false);
        check(new StorageDetails(Map.of(), false, false, true, false), Status.PARTIAL, false);
    }

    @Test
    void currentAndHistoricalSingleFluidReadingsKeepTheirOwnLabels() {
        var polyethylene = ItemKey.fluid("molten.polyethylene", "熔融聚乙烯");
        var iron = ItemKey.smelteryFluid("iron.molten", "熔融铁");
        check(new StorageDetails(Map.of(polyethylene, 52), false, false, false, false), Status.RECORDED, true);
        check(new StorageDetails(Map.of(polyethylene, 52), false, false, false, true), Status.HISTORICAL, true);
        check(new StorageDetails(Map.of(iron, 144), false, false, false, false), Status.RECORDED, true);
        check(new StorageDetails(Map.of(WATER, 1), false, false, false, false), Status.RECORDED, true);
    }

    @Test
    void aSingleVisibleFluidDoesNotImplyTheRestOfTheContainerIsEmpty() {
        var visible = Map.of(WATER, 1_000);
        check(new StorageDetails(visible, false, false, true, false), Status.PARTIAL, false);
        check(new StorageDetails(visible, false, false, true, true), Status.PARTIAL, false);
        for (var status : List.of(Status.UNCHECKED, Status.EMPTY, Status.RESTRICTED)) {
            assertFalse(StorageContents.singleFluid(List.copyOf(visible.entrySet()), status), status::name);
        }
    }

    @Test
    void bucketsFilledCellsAndMixedInventoriesStayInTheList() {
        var cell = ItemKey.of("gregtech:gt.metaitem.01#fluid=water", 32405, "通用流体单元 (水)");
        check(new StorageDetails(Map.of(BUCKET, 1), false, false, false, false), Status.RECORDED, false);
        check(new StorageDetails(Map.of(cell, 4), false, false, false, false), Status.RECORDED, false);
        check(new StorageDetails(Map.of(cell, 4, WATER, 4_000), false, false, false, false), Status.RECORDED, false);
        check(new StorageDetails(Map.of(WATER, 1, ItemKey.fluid("lava"), 2_000), false, false, false, true),
                Status.HISTORICAL, false);
    }

    @Test
    void singleFluidRequiresOnePositiveQuantity() {
        for (var status : List.of(Status.RECORDED, Status.HISTORICAL)) {
            assertFalse(StorageContents.singleFluid(List.of(), status));
            assertFalse(StorageContents.singleFluid(List.of(Map.entry(WATER, 0)), status));
            assertFalse(StorageContents.singleFluid(List.of(Map.entry(WATER, -1)), status));
            assertTrue(StorageContents.singleFluid(List.of(Map.entry(WATER, 10_000_000)), status));
        }
    }

    @Test
    void gridKeepsTheFluidNameAndQualifiesHistoricalAndCappedAmounts() {
        var oil = ItemKey.fluid("creosote", "杂酚油");
        var current = StorageContents.preview(new StorageDetails(Map.of(oil, 301_272_350), false, false, false, false));
        assertEquals("杂酚油 · 301,272,350 L", current.description());
        var old = StorageContents.preview(new StorageDetails(Map.of(oil, 10_000_000), false, false, false, true, true));
        assertTrue(old.historical());
        assertTrue(old.description().endsWith("杂酚油 · ≥ 10,000,000 L"));
        check(new StorageDetails(Map.of(oil, 5), false, true, false, false), Status.RESTRICTED, false);
    }

    @Test
    void litresPreserveEveryUnitAndUseStableThousandsSeparators() {
        assertEquals("≥ 10,000,000 L", StorageContents.litres(10_000_000, true));
        assertEquals("1 L", StorageContents.litres(1, false));
        assertEquals("52 L", StorageContents.litres(52, false));
        assertEquals("1,000 L", StorageContents.litres(1_000, false));
        assertEquals("1,234,567 L", StorageContents.litres(1_234_567, false));
        assertEquals("10,000,000 L", StorageContents.litres(10_000_000, false));
        assertEquals("2,147,483,647 L", StorageContents.litres(Integer.MAX_VALUE, false));
    }
}
