package com.gtnhrts.compat;

import com.gtnhrts.production.recipe.ItemKey;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Ae2WithdrawalTest {
    @Test
    void cellsWaitForRealAeIdentityWhileOrdinaryItemsKeepTheFallback() {
        assertTrue(Ae2Withdrawal.requiresRealStack(ItemKey.of("IC2:itemCellEmpty", 0, "空单元")));
        assertTrue(Ae2Withdrawal.requiresRealStack(ItemKey.of("IC2:itemCellEmpty", 1, "水单元")));
        assertTrue(Ae2Withdrawal.requiresRealStack(ItemKey.of("IC2:itemFluidCell")));
        assertTrue(Ae2Withdrawal.requiresRealStack(ItemKey.of("IC2:itemFluidCell#fluid=water")));
        assertTrue(Ae2Withdrawal.requiresRealStack(ItemKey.fluid("water")));
        assertTrue(Ae2Withdrawal.requiresRealStack(new ItemKey("gregtech:gt.metaitem.01", 30001, "氧单元", Set.of("cellOxygen"))));
        assertFalse(Ae2Withdrawal.requiresRealStack(ItemKey.of("minecraft:iron_ingot")));
        assertFalse(Ae2Withdrawal.requiresRealStack(new ItemKey("test:fiber", 0, "纤维", Set.of("cellulose"))));
    }

    @Test
    void fullStackUsesRealCapacityAndCannotOverflow() {
        assertFalse(Ae2Withdrawal.canTakeStack(16, 64, 1));
        assertTrue(Ae2Withdrawal.canTakeStack(16, 16, 1));
        assertFalse(Ae2Withdrawal.canTakeStack(16000, 64, 1000));
        assertTrue(Ae2Withdrawal.canTakeStack(16000, 64, 250));
        assertFalse(Ae2Withdrawal.canTakeStack(64000, 64, 0));
        assertFalse(Ae2Withdrawal.canTakeStack(Integer.MAX_VALUE, 64, Integer.MAX_VALUE));
    }
}
