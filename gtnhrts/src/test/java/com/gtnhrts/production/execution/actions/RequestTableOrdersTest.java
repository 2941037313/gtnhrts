package com.gtnhrts.production.execution.actions;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RequestTableOrdersTest {
    @TempDir Path base;
    private final UUID player = UUID.randomUUID();
    private final BlockPos3 table = new BlockPos3(-10, 64, 30);
    private final String key = "minecraft:redstone@0";

    @Test
    void cancelledFetchReusesUncollectedOrderEvenAfterRestart() throws IOException {
        var first = new RequestTableOrders(base, "server#d0", player);
        first.submit(key, table, 64);
        first.credit(key, table, 40);
        var next = new RequestTableOrders(base, "server#d0", player);
        assertEquals(new RequestTableOrders.Order(table, 24), next.read(key));
        assertThrows(IOException.class, () -> next.submit(key, table, 24));
        assertThrows(IOException.class, () -> next.credit(key, table.up(), 24));
        assertThrows(IOException.class, () -> next.credit(key, table, 25));
        assertNull(new RequestTableOrders(base, "server#d1", player).read(key));
        assertNull(new RequestTableOrders(base, "server#d0", UUID.randomUUID()).read(key));
        next.credit(key, table, 24);
        assertNull(first.read(key));
        first.submit(key, table.up(), 1);
        assertEquals(table.up(), next.read(key).table());
    }

    @Test
    void inventoryFullNeverCompletesAZeroProgressFetchOrDirectRequest() {
        assertFalse(RequestTableBatch.partialSuccess(0, 2));
        assertFalse(RequestTableBatch.partialSuccess(12, -1));
        assertTrue(RequestTableBatch.partialSuccess(12, 0));
    }

    @Test
    void onlyCreditTheRemainderWhenMoreItemsMergeIntoTheSlot() {
        var batch = new RequestTableBatch();
        batch.start(24, 24, 64);
        assertEquals(24, batch.limitMove(64));
        assertTrue(batch.credit(16, 16, 80));
        assertEquals(8, batch.limitMove(64));
        assertTrue(batch.credit(8, 8, 64));
        assertEquals(64, batch.limitMove(64));
    }
}
