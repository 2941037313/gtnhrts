package com.gtnhrts.rts.test.autocore.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.item.FluidDisplay;
import com.gtnhrts.rts.autocore.item.ItemDisplay;
import com.gtnhrts.rts.autocore.item.ItemDisplayKeys;
import org.junit.jupiter.api.Test;

final class ItemDisplayFallbackTest {

    @Test
    void plainNameStripsOnlyFormattingPairsAndKeepsDisplayText() {
        assertEquals("Stone", ItemDisplay.plain("§aStone§r"));
        assertEquals("Iron Ingot", ItemDisplay.plain("Iron Ingot"));
        assertEquals("a§", ItemDisplay.plain("§aa§"));
        assertEquals("", ItemDisplay.plain("§a§b"));
        assertEquals("未知物品", ItemDisplay.plain("§6未知物品"));
        assertThrows(NullPointerException.class, () -> ItemDisplay.plain(null));
    }

    @Test
    void displayRecordsCarryReliableAndFallbackFlagsWithoutBecomingIdentity() {
        ItemKey before = ItemKey.of("minecraft:stone", 0, "L1;");
        ItemDisplay real = new ItemDisplay("minecraft:stone", 0, "§aStone", "Stone", "minecraft:stone:0",
                "minecraft", "My Stone", true, "");
        ItemDisplay otherLanguage = new ItemDisplay("minecraft:stone", 0, "石头", "石头", "minecraft:stone:0",
                "minecraft", "My Stone", true, "");
        ItemDisplay fallback = new ItemDisplay("minecraft:stone", 0, "minecraft:stone", "minecraft:stone",
                "minecraft:stone:0", "minecraft", "", false, ItemDisplayKeys.FALLBACK);
        assertTrue(real.reliable());
        assertFalse(fallback.reliable());
        assertEquals("minecraft:stone:0", real.iconKey());
        assertEquals(real.iconKey(), fallback.iconKey());
        assertNotEquals(real, otherLanguage);
        assertEquals(before, ItemKey.of("minecraft:stone", 0, "L1;"));
        assertEquals(before.canonical(), ItemKey.of("minecraft:stone", 0, "L1;").canonical());
        assertNotEquals(before, ItemKey.of("minecraft:stone", 0, "L2;"));
        assertEquals(ItemDisplayKeys.FALLBACK, fallback.messageKey());
        assertEquals("", new ItemDisplay("a:b", 1, "x", "x", "a:b:1", "a", null, false, null).customName());
    }

    @Test
    void unknownAndWrongWidthDisplaysAreDistinctAndStableConstants() {
        ItemDisplay unknown = new ItemDisplay("unknown", 0, "unknown", "unknown", "unknown:0", "unknown",
                "", false, ItemDisplayKeys.UNKNOWN_ITEM);
        FluidDisplay unknownFluid = new FluidDisplay("unknown", "unknown", "unknown", "unknown", false,
                ItemDisplayKeys.UNKNOWN_FLUID);
        assertEquals("rts.automation.item.display.unknown-item", unknown.messageKey());
        assertEquals("rts.automation.item.display.unknown-fluid", unknownFluid.messageKey());
        assertEquals("rts.automation.item.display.fallback", ItemDisplayKeys.FALLBACK);
        assertEquals("rts.automation.item.display.icon-fallback", ItemDisplayKeys.ICON_FALLBACK);
        assertEquals("unknown:0", unknown.iconKey());
        assertFalse(unknown.reliable());
        assertFalse(unknownFluid.reliable());
        FluidDisplay real = new FluidDisplay("steam", "Steam", "Steam", "steam", true, "");
        assertTrue(real.reliable());
        assertThrows(IllegalArgumentException.class,
                () -> new ItemDisplay("a:b", -1, "x", "x", "a:b:-1", "a", "", true, ""));
        assertThrows(NullPointerException.class,
                () -> new FluidDisplay(null, "x", "x", "x", true, ""));
    }

    @Test
    void sameDisplayNameWithDifferentNbtOrMetadataNeverBecomesEqual() {
        ItemKey plain = ItemKey.of("minecraft:stone", 0, "");
        ItemKey renamedTag = ItemKey.of("minecraft:stone", 0, "C1:{1:xL1;}");
        ItemKey otherMeta = ItemKey.of("minecraft:stone", 1, "");
        String sameName = "Stone";
        assertNotEquals(plain, renamedTag);
        assertNotEquals(plain, otherMeta);
        assertEquals(sameName + ":" + plain.normalizedNbt().length(), "Stone:0");
    }
}
