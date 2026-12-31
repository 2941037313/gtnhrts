package com.gtnhrts;

import com.google.gson.JsonParser;
import com.google.gson.JsonObject;
import com.gtnhrts.production.execution.ProductionRecorder;
import com.gtnhrts.production.execution.ProductionRecorder.Archive;
import com.gtnhrts.production.execution.ProductionRecorder.Event;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.zip.GZIPInputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class FaultReportsTest {
    @Test void usesCustomReportDomain() {
        assertEquals("https://reports.ninchan.asia/v1/reports", FaultReports.ENDPOINT);
    }

    private static BlackBox.Fault tube(String reason) {
        return new BlackBox.Fault("合成执行", "dim=0 player=(48,62,19) container=Solidifier window=12",
                "order=玻璃管 x4 completed=0/1 action=MachineProcessAction stage=1", reason,
                "RuntimeException: secret\n\tat com.gtnhrts.production.ProductionJob.tick(ProductionJob.java:12)\n"
                        + "\tat third.party.Other.foo(Other.java:1)",
                "机器=固化器 phase=LOAD pos=(45,63,21) molten.glass=576L\nserver=example.org",
                "bag[0]=IC2:itemFluidCell@0x1(molten.glass=576L) bag[35]=gt:item@4x1 "
                        + "cursor[0]=gt:mold@2x1 window[1]=gt:cell@0x4 customName=private");
    }

    @Test void anOldMachineMessageDoesNotTurnAnEmptyOutputIntoAFailedTransfer() {
        var cause = "已检查输出，未见新产物，GT 显示（未确认属于本批）未找到可用合成表\n"
                + "已收=0/2 空访=4 控制器复核=2\nremainingItemsToLoad={玄钢粉 (gregtech:gt.metaitem.01:2364)=0}";
        var report = new String(FaultReports.encode(tube(cause), "", "test", ""), StandardCharsets.UTF_8);
        assertTrue(report.contains("机器输出未收齐"));
        assertFalse(report.contains("物品转移未确认"));
        assertFalse(report.contains("remainingItemsToLoad"));
    }

    @Test void longProductionPlanCanLoseItsTailButNotTheCurrentPortsAndAmounts() {
        var solid = "工序 15 已确认合计 LOAD @(4, 64, -17) gregtech:gt.metaitem.01@2364 2件";
        var gas = "工序 15 已确认合计 LOAD @(5, 64, -17) fluid:oxygen@0 2000L";
        var detail = solid + "\n" + gas + "\nremainingItemsToLoad=[gregtech:gt.metaitem.01@2364=0]"
                + "\nNBT={display:private}\n" + "合成树".repeat(8000);
        var failure = new BlackBox.Fault("合成执行", "", "action=MultiblockProcessAction", "已检查输出，未见新产物",
                "", detail, "");
        var text = new String(FaultReports.encode(failure, "", "test", "走向出口\n".repeat(1500)), StandardCharsets.UTF_8);
        var result = new JsonParser().parse(text).getAsJsonObject().get("details").getAsString();
        assertTrue(result.contains(solid));
        assertTrue(result.contains(gas));
        assertTrue(result.contains("remainingItemsToLoad"));
        assertFalse(result.contains("private"));
    }

    @Test void filteredReasonKeepsOnlyFixedCategoryAndSeparateOutcome() {
        var text = new String(FaultReports.encode(tube("输出未确认 token=hidden-private\n最终暂停 重试次数=2"),
                "Alex", "test", ""), StandardCharsets.UTF_8);
        assertTrue(text.contains("物品转移未确认"));
        assertTrue(text.contains("最终暂停 重试次数=2"));
        assertFalse(text.contains("hidden-private"));
    }

    @Test void aFilteredMachineErrorRetainsOnlyTheOperationWhenTheCauseIsUnknown() {
        var report = FaultReports.encode(tube("token=hidden-private"), "", "test", "");
        var text = new String(report, StandardCharsets.UTF_8);
        assertTrue(text.contains("单机加工中断"));
        assertFalse(text.contains("hidden-private"));
        assertEquals("机器供液或余液待核对", FaultReports.category("输出仓余液未确认"));
        assertEquals("交互窗口变化", FaultReports.category("控制器窗口关闭"));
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
        instance.fault(new BlackBox.Fault("拆除", "", "", "已拦截防误拆周围方块", "", "", ""), "", "test");
        instance.fault(new BlackBox.Fault("取物", "", "", "左键有秒破抽屉的风险", "", "", ""), "", "test");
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

    private static Event event(ProductionRecorder.File file, Object data) {
        return new Event(new UUID(0, 1), new UUID(0, 2), 7, 1, 2, 3, 4, 0, 1, 2, file, "TEST", data, 0);
    }

    private static Archive archive(Object plan, Object storage, List<Event> actions) {
        return new Archive(event(ProductionRecorder.File.METADATA, Map.of("target", "stone")),
                event(ProductionRecorder.File.PLAN, plan),
                event(ProductionRecorder.File.INITIAL, Map.of("cachedStorage", storage, "slots", "kept")),
                null, null, Map.of(), List.of(event(ProductionRecorder.File.DECISIONS, "DISPATCH")),
                actions, List.of(event(ProductionRecorder.File.TRANSFERS, "FETCH")),
                List.of(event(ProductionRecorder.File.MACHINES, "OBSERVED")));
    }

    private static JsonObject unpack(byte[] bytes) throws Exception {
        var data = new JsonParser().parse(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals(2, data.get("schema").getAsInt());
        assertEquals(12, data.entrySet().size());
        byte[] gz = Base64.getDecoder().decode(data.get("archive").getAsString());
        assertTrue(gz.length <= 512 * 1024);
        assertEquals(0x1f, gz[0] & 255);
        assertEquals(0x8b, gz[1] & 255);
        try (var input = new GZIPInputStream(new ByteArrayInputStream(gz))) {
            return new JsonParser().parse(new String(input.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    @Test void archiveRedactsValuesAndMapKeysWithoutChangingLocalEvents() throws Exception {
        var details = Map.of("actor", "alex", "items", Map.of("Alex:stone@0", 1, "email@private.net", 2),
                "token", "hidden-value", "serverAddress", "hidden-value", "notes", List.of("D:/private/save", "/home/private/instance",
                        "C:\\private\\game", "client@private.invalid", "192.168.1.8", "2001:db8::1",
                        "password=private", "decafbad".repeat(2), "aabbccdd".repeat(5), "https://private.example", "NBT={owner:private}"));
        var copy = archive(details, "cache", List.of(event(ProductionRecorder.File.ACTIONS, "Alex moved")));
        var root = unpack(FaultReports.encode(tube("failure"), "Alex", "test", "", copy));
        String json = root.toString();
        for (String bad : List.of("Alex", "alex", "private", "00000000-", "aabbccdd", "decafbad", "192.168", "2001:db8",
                "hidden-value", "password", "token")) assertFalse(json.contains(bad), bad);
        for (String expected : List.of("[id]", "[player]:stone@0", "[player] moved", "DISPATCH", "FETCH", "OBSERVED"))
            assertTrue(json.contains(expected), expected);
        assertEquals(details, copy.plan().data());
    }

    private static List<String> noise() {
        Random random = new Random(42);
        return java.util.stream.IntStream.range(0, 800).mapToObj(i -> {
            byte[] bytes = new byte[900];
            random.nextBytes(bytes);
            return Base64.getUrlEncoder().encodeToString(bytes);
        }).toList();
    }

    @Test void trimCacheAndOldEventsBeforeGivingUpOnAReport() throws Exception {
        var noise = noise();
        var actions = new java.util.ArrayList<Event>();
        for (int i = 0; i < 100; i++)
            actions.add(event(ProductionRecorder.File.ACTIONS, noise.subList(i * 8, i * 8 + 8)));
        actions.add(event(ProductionRecorder.File.ACTIONS, "latest"));
        var snapshot = archive("important plan", noise, actions);
        var root = unpack(FaultReports.encode(tube("fault"), "", "test", "", snapshot));
        assertTrue(root.get("trimmed").getAsBoolean());
        assertFalse(root.toString().contains("cachedStorage"));
        assertTrue(root.getAsJsonArray("actions").size() < actions.size());
        for (String expected : List.of("metadata", "important plan", "latest", "kept", "DISPATCH", "FETCH", "OBSERVED"))
            assertTrue(root.toString().contains(expected));
    }

    @Test void oversizedPlanAndEncodingErrorsFallBackToIdenticalLegacyBytes() {
        byte[] expected = FaultReports.encode(tube("failure"), "", "test", "recent");
        for (Object plan : List.of(noise(), Double.NaN)) {
            assertArrayEquals(expected, FaultReports.encode(tube("failure"), "", "test", "recent",
                    archive(plan, "empty", List.of())));
        }
    }

    @Test void captureRunsOnlyForAcceptedFaultsAndNeverOnTheSenderThread() throws Exception {
        var sent = new LinkedBlockingQueue<byte[]>();
        Thread caller = Thread.currentThread();
        var instance = new FaultReports(body -> {
            assertNotSame(caller, Thread.currentThread());
            sent.add(body);
            return 1;
        }, () -> 0);
        instance.fault(tube("disabled"), "", "", () -> fail("disabled"));
        instance.enable(true);
        instance.fault(tube("first"), "", "", () -> {
            assertSame(caller, Thread.currentThread());
            return archive("first", "empty", List.of());
        });
        instance.fault(tube("first"), "", "", () -> fail("duplicate"));
        assertTrue(unpack(sent.poll(5, TimeUnit.SECONDS)).toString().contains("first"));
        instance.fault(tube("second"), "", "", () -> { throw new IllegalStateException(); });
        assertArrayEquals(FaultReports.encode(tube("second"), "", "", ""), sent.poll(5, TimeUnit.SECONDS));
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
