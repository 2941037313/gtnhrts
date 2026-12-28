package com.gtnhrts.interaction.window;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.Container;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InventoryReturnSyncTest {
    private static final class DummyBag extends Container {
        @Override
        public boolean canInteractWith(EntityPlayer player) {
            return true;
        }
    }

    @AfterEach
    void cleanup() {
        InventoryReturnSync.resetForTest();
    }

    @Test
    void waitsUntilModifiedBagSlotReturnsFromServerBeforeNextOpen() {
        Container bag = new DummyBag();
        // 模拟关闭熔炉 #3 后，25 号背包槽（铜锭）等待服务端回发 S2FPacketSetSlot(window=0, slot=25)
        InventoryReturnSync.armForTest(bag, 100, 25);
        assertTrue(InventoryReturnSync.waitingAtTick(bag, 100));
        assertTrue(InventoryReturnSync.waitingAtTick(bag, 103));

        // 收到其他无关槽位同步不能提前放行
        InventoryReturnSync.slotApplied(bag, 12);
        assertTrue(InventoryReturnSync.waitingAtTick(bag, 104));

        // 收到 25 号槽的 window=0 同步后立即解除屏障，允许右键打开相邻熔炉 #4
        InventoryReturnSync.slotApplied(bag, 25);
        assertFalse(InventoryReturnSync.waitingAtTick(bag, 104));
    }

    @Test
    void fullWindowSyncAndTimeoutBothReleaseBarrierCleanly() {
        Container bag = new DummyBag();
        InventoryReturnSync.armForTest(bag, 200, 25, 26);
        assertTrue(InventoryReturnSync.waitingAtTick(bag, 205));

        // S30PacketWindowItems(window=0) 整窗同步一次清空全部待确认槽位
        InventoryReturnSync.windowApplied(bag);
        assertFalse(InventoryReturnSync.waitingAtTick(bag, 205));

        // 若服务端未回发同步包，超过 MAX_WAIT_TICKS (20t) 后自动超时放行，绝不死锁
        InventoryReturnSync.armForTest(bag, 300, 25);
        assertTrue(InventoryReturnSync.waitingAtTick(bag, 319));
        assertFalse(InventoryReturnSync.waitingAtTick(bag, 320));
        assertFalse(InventoryReturnSync.waitingAtTick(bag, 321));

        // 无任何变动槽位时不产生等待
        InventoryReturnSync.armForTest(bag, 400);
        assertFalse(InventoryReturnSync.waitingAtTick(bag, 400));
    }
}
