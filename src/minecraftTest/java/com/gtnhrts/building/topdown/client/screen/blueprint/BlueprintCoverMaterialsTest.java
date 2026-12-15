package com.gtnhrts.building.topdown.client.screen.blueprint;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BlueprintCoverMaterialsTest {
    @Test
    void eachFaceCostsOnePlateAndVariantsDoNotShareStock() {
        Map<String, BlueprintMaterial> rows = new LinkedHashMap<>();
        Item item = new Item();
        ItemStack plate = new ItemStack(item, 32, 1);
        BlueprintMaterial.add(rows, plate, "test:plate@1", false, false);
        BlueprintMaterial.add(rows, plate, "test:plate@1", false, true);
        BlueprintMaterial.add(rows, plate, "test:plate@1", false, true);
        BlueprintMaterial.add(rows, new ItemStack(item, 1, 2), "test:plate@2", false, true);
        assertEquals(2, rows.size());
        BlueprintMaterial first = rows.get("item:test:plate@1");
        assertEquals(3, first.count());
        assertEquals(2, first.coverCount());
        assertEquals(1, rows.get("item:test:plate@2").count());
    }
}
