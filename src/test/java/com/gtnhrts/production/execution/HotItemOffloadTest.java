package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HotItemOffloadTest {
    private static final ItemKey TANTALUM = ItemKey.of("gregtech:gt.metaitem.01", 12080, "热钽锭");
    private static final ItemKey TITANIUM = ItemKey.of("gregtech:gt.metaitem.01", 12028, "热钛锭");
    private static final BlockPos3 CHEST = new BlockPos3(1, 64, 1);
    private final HotItemOffload offload = new HotItemOffload();

    @Test
    void reservedSixthHotbarSlotNeverStartsAChestSearch() {
        // 冷冻机拿走了主背包里的锭，剩下的三锭在开工前已占用的快捷栏第六格。
        for (int tick = 0; tick < 300; tick++) {
            assertNull(offload.plan(Map.of(5, TANTALUM), Set.of(), slot -> slot < 9,
                    () -> fail("没有可存槽位时不应查找仓库")));
        }
    }

    @Test
    void onlyMovableHazardsAreBoundToTheTrip() {
        Map<Integer, ItemKey> inventory = new HashMap<>(Map.of(5, TANTALUM, 9, TANTALUM, 10, TITANIUM));
        StorageDepositAction action = offload.plan(inventory, Set.of(TITANIUM), slot -> slot == 5, () -> CHEST);
        inventory.clear();
        assertEquals(CHEST, action.getChestPos());
        assertEquals(Map.of(9, TANTALUM), action.hotOffloadSlots());
        assertEquals("防烫暂存", action.depositModeLabel());
        assertTrue(new StorageDepositAction(CHEST, Set.of(), 4).hotOffloadSlots().isEmpty());
    }

    @Test
    void noMatchWaitsForSourceChangeAndDoesNotBlacklistTheChest() {
        Map<Integer, ItemKey> before = Map.of(9, TANTALUM);
        StorageDepositAction action = offload.plan(before, Set.of(), slot -> false, () -> CHEST);
        offload.noMatch(action.hotOffloadSlots());
        for (int tick = 0; tick < 300; tick++) {
            assertNull(offload.plan(before, Set.of(), slot -> false, () -> fail("重复开箱")));
        }
        var moved = offload.plan(Map.of(10, TANTALUM), Set.of(), slot -> false, () -> CHEST);
        assertEquals(CHEST, moved.getChestPos());
        offload.noMatch(moved.hotOffloadSlots());
        var replaced = offload.plan(Map.of(10, TITANIUM), Set.of(), slot -> false, () -> CHEST);
        assertEquals(Map.of(10, TITANIUM), replaced.hotOffloadSlots());
    }

    @Test
    void reservedInputsAndNewlyUnlockedSlotsAreReevaluated() {
        Map<Integer, ItemKey> hotbar = Map.of(5, TANTALUM);
        offload.noMatch(hotbar);
        assertNull(offload.plan(hotbar, Set.of(), slot -> true, () -> fail("受保护的格子")));
        assertNotNull(offload.plan(hotbar, Set.of(), slot -> false, () -> CHEST));
        assertNull(offload.plan(hotbar, Set.of(ItemKey.of(TANTALUM.registryId, ItemKey.WILDCARD_META)),
                slot -> false, () -> fail("正在凑料的工序仍需要该物品")));
        assertNull(offload.plan(hotbar, Set.of(), slot -> false, () -> null));
        assertNotNull(offload.plan(hotbar, Set.of(), slot -> false, () -> CHEST));
    }
}
