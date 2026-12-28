package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HotItemInventoryTest {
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
