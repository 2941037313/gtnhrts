package com.gtnhrts;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class FaultReportsTest {
    private static BlackBox.Fault tube(String reason) {
        return new BlackBox.Fault("合成执行", "dim=0 player=(48,62,19) container=Solidifier window=12",
                "order=玻璃管 x4 completed=0/1 action=MachineProcessAction stage=1", reason,
                "RuntimeException: secret\n\tat com.gtnhrts.production.ProductionJob.tick(ProductionJob.java:12)\n"
                        + "\tat third.party.Other.foo(Other.java:1)",
                "机器=固化器 phase=LOAD pos=(45,63,21) molten.glass=576L\nserver=example.org",
                "bag[0]=IC2:itemFluidCell@0x1(molten.glass=576L) bag[35]=gt:item@4x1 "
                        + "cursor[0]=gt:mold@2x1 window[1]=gt:cell@0x4 customName=private");
    }

    @Test void reportContainsRealSlotFactsWithoutRawClientOrIdentityData() {
        var bytes = FaultReports.encode(tube("窗口已变化"), "Alex", "test",
                "Alex CLICK_PENDING slot=7 window=12\norder=11223344-ffff-abcd-0000-123456789012\n"
                + "https://private.invalid\n10.12.14.16:123\nD:\\private\\client.log\n"
                + "Authorization: abc\nchat=private\nNBT={display:private}");
        String text = new String(bytes, StandardCharsets.UTF_8);
        var data = new JsonParser().parse(text).getAsJsonObject();
        assertEquals(1, data.get("schema").getAsInt());
        assertEquals(11, data.entrySet().size());
        for (String expected : new String[] {"molten.glass=576L", "bag[35]", "cursor[0]", "window[1]", "玻璃管",
                "slot=7", "player=(48,62,19)", "phase=LOAD", "ProductionJob.java:12"})
            assertTrue(text.contains(expected), expected);
        for (String excluded : new String[] {"Alex", "11223344", "10.12.", "private", "example.org",
                "secret", "Other.java", "Authorization", "NBT", "customName"})
            assertFalse(text.contains(excluded), excluded);
    }

    @Test void disabledAndManualEventsNeverLeaveTheGameAndBurstsAreCoalesced() throws Exception {
        var clock = new AtomicLong();
        var sent = new LinkedBlockingQueue<String>();
        var instance = new FaultReports(body -> {
            sent.add(new String(body, StandardCharsets.UTF_8));
            return 123;
        }, clock::get);
        instance.event("old-actions");
        instance.fault(tube("disabled"), "", "test");
        instance.enable(true);
        instance.event("previous-order");
        instance.reset();
        instance.event("last-action");
        for (String kind : new String[]{"手动暂停", "手动停止", "其它"})
            instance.fault(new BlackBox.Fault(kind, "", "", kind, "", "", ""), "", "test");
        for (int i = 0; i < 50; i++) instance.fault(tube("sync"), "", "test");
        String first = sent.poll(3, TimeUnit.SECONDS);
        assertNotNull(first);
        assertTrue(first.contains("last-action"));
        assertFalse(first.contains("old-actions"));
        assertFalse(first.contains("previous-order"));
        clock.addAndGet(600_001);
        instance.fault(tube("sync"), "", "test");
        assertNotNull(sent.poll(3, TimeUnit.SECONDS));
        instance.fault(tube("different"), "", "test");
        String next = sent.poll(3, TimeUnit.SECONDS);
        assertNotNull(next);
        assertTrue(next.contains("different"));
        assertEquals(123, instance.lastReport());
        instance.enable(false);
        assertEquals(0, instance.lastReport());
    }

    @Test void anUnavailableReceiverDoesNotBlockTheGameOrFlushPendingFaultsAfterDisable() throws Exception {
        var sent = new LinkedBlockingQueue<String>();
        CountDownLatch unlock = new CountDownLatch(1);
        var instance = new FaultReports(body -> {
            sent.add(new String(body, StandardCharsets.UTF_8));
            try { unlock.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            throw new java.io.IOException("offline");
        }, () -> 0);
        instance.enable(true);
        instance.fault(tube("first"), "", "");
        assertNotNull(sent.poll(3, TimeUnit.SECONDS));
        instance.fault(tube("discard"), "", "");
        instance.enable(false);
        unlock.countDown();
        instance.enable(true);
        instance.fault(tube("next"), "", "");
        String next = sent.poll(3, TimeUnit.SECONDS);
        assertNotNull(next);
        assertTrue(next.contains("next"));
    }

    @Test void utf8LimitPreservesTheCursorAndTheRecentClick() {
        var f = tube("missing");
        var huge = new BlackBox.Fault(f.type(), f.location(), f.context(), f.reason(), "",
                "原料不足 ".repeat(2400), f.snapshot() + " window[4]=gt:ore@0x1".repeat(900));
        byte[] result = FaultReports.encode(huge, "", "test", "状态 ".repeat(3900) + "CLICK_UNKNOWN");
        assertTrue(result.length <= FaultReports.MAX_BYTES);
        String text = new String(result, StandardCharsets.UTF_8);
        assertTrue(text.contains("cursor[0]"));
        assertTrue(text.contains("CLICK_UNKNOWN"));
    }
}
