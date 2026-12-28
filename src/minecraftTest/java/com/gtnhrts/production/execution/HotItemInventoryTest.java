package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotItemInventoryTest {
    @Test void moltenGlassCellsRequireProtectionEvenWithNoFluidSuffixOrDownstreamDelay() {
        var glass = new ItemKey("gregtech:gt.metaitem.01", 30013, "玻璃单元", Set.of("cellMoltenGlass"));
        assertTrue(HotItemSafetyHelper.isHotKey(glass));
        assertTrue(HotItemSafetyHelper.isFluidOrCell(glass));
        assertTrue(HotItemSafetyHelper.isFluidOrCell(ItemKey.of("IC2:itemFluidCell#fluid=molten.glass", 0)));
        assertFalse(HotItemSafetyHelper.isFluidOrCell(ItemKey.of("gregtech:gt.metaitem.01", 12080, "热钽锭")));
        assertFalse(HotItemSafetyHelper.isHotKey(ItemKey.of("IC2:itemFluidCell#fluid=oil", 0)));
        assertTrue(HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                3.0f, glass.registryId, glass.meta, "molten.glass", 1500, false, null, null));
        assertFalse(HotItemSafetyHelper.ProtectionPolicy.isLiveStackScaldOrFrostHazard(
                0.0f, "IC2:itemFluidCell", 0, "molten.glass", 1500, false, null, null));
    }

    public static final class Armor {
        static final Armor worn = new Armor();
        public float fireResistance;
        public static Armor get(net.minecraft.entity.player.EntityPlayer player) { return worn; }
    }

    @Test void honorTheArmorHandlersActualFireImmunityThreshold() throws ReflectiveOperationException {
        var protection = new HotItemSafetyHelper.ArmorFireResistance(Armor.class);
        Armor.worn.fireResistance = 0.99f;
        assertEquals(false, protection.protects(null));
        Armor.worn.fireResistance = 1f;
        assertEquals(true, protection.protects(null));
        Armor.worn.fireResistance = 0f;
        assertEquals(false, protection.protects(null));
    }

    @Test
    void scanPreservesSlotNumbersAndExcludesBackhandAndEmptyStacks() {
        ItemStack[] inventory = new ItemStack[37];
        Item hot = new Item();
        inventory[5] = new ItemStack(hot, 3, 12080);
        inventory[9] = new ItemStack(hot, 1, 12080);
        inventory[10] = new ItemStack(hot, 0, 12080);
        inventory[35] = new ItemStack(new Item());
        inventory[36] = new ItemStack(hot, 1, 12080);
        ItemKey key = ItemKey.of("gregtech:gt.metaitem.01", 12080, "热钽锭");
        assertEquals(Map.of(5, key, 9, key),
                HotItemSafetyHelper.unprotectedHotSlots(inventory, st -> st.getItem() == hot ? key : null));
    }
}
