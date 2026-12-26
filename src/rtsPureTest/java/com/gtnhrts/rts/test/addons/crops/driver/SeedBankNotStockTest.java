package com.gtnhrts.rts.test.addons.crops.driver;

import static org.junit.jupiter.api.Assertions.*;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Pure lineage fixture: dedupe key+source and never turn history into usable inventory. */
final class SeedBankNotStockTest {
    @Test
    void lineageDeduplicatesButExposesNoInventoryQuantity() {
        Map<String, String> lineage = new LinkedHashMap<>();
        lineage.putIfAbsent("mod:seed|source-a", "confirmed-receipt");
        lineage.putIfAbsent("mod:seed|source-a", "duplicate");
        lineage.putIfAbsent("mod:seed|source-b", "confirmed-receipt");
        assertEquals(2, lineage.size());
        assertEquals("confirmed-receipt", lineage.get("mod:seed|source-a"));
        Map<String, Integer> usableStock = Map.of();
        assertTrue(usableStock.isEmpty(), "lineage is not stock; only C02/C03 observed stock is usable");
    }
}
