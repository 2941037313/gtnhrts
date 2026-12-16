package com.gtnhrts.world;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class ItemHolderStockTest {
    private static final BlockPos3 EXTRUDER = new BlockPos3(4, 65, 7);
    private static final BlockPos3 NEIGHBOR = new BlockPos3(5, 65, 7);
    private static final ItemKey MOLD = ItemKey.of("test:plate");
    private static final ItemKey ROD = ItemKey.of("test:rod");
    private final ItemHolderStock stock = new ItemHolderStock();

    @Test
    void sixFacesAreCountedOnceAndEachIsVisitedAtMostOnce() {
        Map<Integer, Map<ItemKey, Integer>> faces = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) faces.put(i, Map.of(MOLD, 1));
        assertTrue(stock.update(EXTRUDER, faces));
        assertFalse(stock.update(EXTRUDER, faces));
        Map<BlockPos3, Map<ItemKey, Integer>> totals = new HashMap<>();
        stock.forEach(totals::put);
        assertEquals(Map.of(EXTRUDER, Map.of(MOLD, 6)), totals);
        Set<Integer> visited = new HashSet<>();
        for (int i = 0; i < 6; i++) {
            int side = stock.findSide(EXTRUDER, Map.of(MOLD, 6 - i), visited);
            assertTrue(side >= 0 && visited.add(side));
        }
        assertEquals(-1, stock.findSide(EXTRUDER, Map.of(MOLD, 1), visited));
    }

    @Test
    void changedCoverNeverBorrowsAnAdjacentMachinesSlots() {
        stock.update(EXTRUDER, Map.of(0, Map.of(MOLD, 1), 2, Map.of(ROD, 1)));
        stock.update(NEIGHBOR, Map.of(0, Map.of(ROD, 1)));
        assertEquals(2, stock.findSide(EXTRUDER, Map.of(MOLD, 0, ROD, 1), Set.of()));
        assertTrue(stock.update(EXTRUDER, Map.of(0, Map.of(MOLD, 1))));
        assertEquals(-1, stock.findSide(EXTRUDER, Map.of(ROD, 1), Set.of()));
        assertTrue(stock.update(EXTRUDER, Map.of()));
        assertEquals(-1, stock.findSide(EXTRUDER, Map.of(MOLD, 1), Set.of()));
        assertEquals(0, stock.findSide(NEIGHBOR, Map.of(ROD, 1), Set.of()));
        stock.clear();
        assertEquals(-1, stock.findSide(NEIGHBOR, Map.of(ROD, 1), Set.of()));
    }

    @Test
    void filteringAReadDoesNotCorruptTheNextSnapshot() {
        stock.update(EXTRUDER, Map.of(2, Map.of(MOLD, 1)));
        stock.forEach((pos, snapshot) -> snapshot.clear());
        assertEquals(2, stock.findSide(EXTRUDER, Map.of(MOLD, 1), Set.of()));
    }

    @Test
    void directAndBatchCountsAgreeAfterPartialWithdrawal() {
        stock.update(EXTRUDER, Map.of(2, Map.of(MOLD, 1, ROD, 1), 3, Map.of(MOLD, 1)));
        assertEquals(2, stock.snapshot(EXTRUDER).get(MOLD));
        stock.update(EXTRUDER, Map.of(2, Map.of(ROD, 1), 3, Map.of(MOLD, 1)));
        Map<BlockPos3, Map<ItemKey, Integer>> batch = new HashMap<>();
        stock.forEach(batch::put);
        assertEquals(Map.of(ROD, 1, MOLD, 1), batch.get(EXTRUDER));
        assertEquals(stock.snapshot(EXTRUDER), batch.get(EXTRUDER));
        assertEquals(3, stock.findSide(EXTRUDER, Map.of(MOLD, 1), Set.of()));
        assertTrue(stock.snapshot(NEIGHBOR).isEmpty());
    }

    @Test
    void emptyOrRemovedCoverDoesNotTurnMachinesIntoChests() {
        WorldStation single = WorldStation.gtMachine(EXTRUDER, "extruder", "Extruder", 2, 1, -1);
        WorldStation multi = WorldStation.gtMultiblock(NEIGHBOR, "ebf", "EBF", 2, 2,
                1800, false, List.of(), List.of(), List.of(), List.of(), List.of());
        stock.update(EXTRUDER, Map.of(2, Map.of(MOLD, 1)));
        stock.update(EXTRUDER, Map.of());
        assertEquals(-1, stock.findSide(EXTRUDER, Map.of(MOLD, 1), Set.of()));
        assertTrue(ItemHolderStock.requiresCoverWindow(single));
        assertTrue(ItemHolderStock.requiresCoverWindow(multi));
        assertFalse(ItemHolderStock.requiresCoverWindow(WorldStation.storage(EXTRUDER, "Chest")));
        assertFalse(ItemHolderStock.requiresCoverWindow(WorldStation.storage(NEIGHBOR, "GT Fluid Tank")));
        assertFalse(ItemHolderStock.requiresCoverWindow(null));
    }
}
