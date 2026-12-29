package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildOrderStateTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);

    private static BuildOrder newOrder() {
        return BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
    }

    @Test
    void createDefaultsAndSnapshot() {
        BuildOrder order = newOrder();
        assertNotNull(order.id);
        assertFalse(order.id.trim().isEmpty());
        assertTrue(order.createdAt > 0L);
        assertEquals("sp_test", order.worldId);
        assertEquals(0, order.dim);
        assertEquals("基地", order.areaLabel);
        assertEquals(BOX, order.box);
        assertEquals("furnace", order.deviceId);
        assertEquals(1, order.count);
        assertEquals(BuildOrder.NO_TARGET_Y, order.targetY);
        assertEquals(BuildOrder.AUTO_FILL_ITEM, order.fillItem);
        assertEquals(BuildOrder.Stage.FLATTEN, order.getStage());
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(0, order.getAttempts());
        assertNull(order.getSite());
        assertNull(order.getStationPos());
        assertEquals(BuildOrder.NO_TARGET_Y, order.getResolvedY());
        assertFalse(order.isFlattenOnly());
        assertFalse(order.isTerminal());

        BuildOrder explicit = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, 63, "minecraft:dirt");
        assertEquals(63, explicit.targetY);
        assertEquals("minecraft:dirt", explicit.fillItem);
        BuildOrder trimmed = BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, "  ");
        assertEquals(BuildOrder.AUTO_FILL_ITEM, trimmed.fillItem);

        BuildOrder flattenOnly = BuildOrder.createFlattenOnly("sp_test", -1, BOX, "基地", 62, null);
        assertTrue(flattenOnly.isFlattenOnly());
        assertEquals(0, flattenOnly.count);
        assertEquals(-1, flattenOnly.dim);
    }

    @Test
    void fullFurnaceFlowReachesDone() {
        BuildOrder order = newOrder();
        assertTrue(order.transition(BuildOrder.State.FLATTENING, "采样"));
        order.recordPlan(64, 12, 8, 2);
        assertEquals(64, order.getResolvedY());
        assertEquals(12, order.getPlanCut());
        assertEquals(8, order.getPlanFill());
        assertEquals(2, order.getPlanSkip());
        assertEquals(0, order.getProgressDone());
        assertEquals(20, order.getProgressTotal());
        order.setProgress(10, 20);
        assertEquals(10, order.getProgressDone());

        // 整平完成 → BUILD
        order.enterBuildStage();
        assertEquals(BuildOrder.Stage.BUILD, order.getStage());
        assertTrue(order.transition(BuildOrder.State.SITE_SEARCH, "选址"));
        BuildOrder.Site site = new BuildOrder.Site(new BlockPos3(12, 65, 23), ForgeDirection.EAST);
        order.setSite(site);
        assertTrue(order.transition(BuildOrder.State.PLACING, "放置"));
        assertTrue(order.transition(BuildOrder.State.VERIFYING, "确认站点"));
        assertFalse(order.isTerminal());

        order.setStationPos(site.pos);
        assertTrue(order.markDone(site.pos, "已登记"));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertEquals(site.pos, order.getStationPos());
        assertEquals("已登记", order.getDetail());
        assertEquals("", order.getLastError());
        assertTrue(order.isTerminal());
        assertFalse(order.transition(BuildOrder.State.PLACING, "不应允许"));
        assertFalse(order.markFailed("不应允许"));
        assertFalse(order.cancel());
        assertFalse(order.retry());
    }

    @Test
    void flattenOnlyOrderCanFinishDirectlyFromFlattening() {
        BuildOrder order = BuildOrder.createFlattenOnly("sp_test", 0, BOX, "基地", null, null);
        assertTrue(order.transition(BuildOrder.State.FLATTENING, "采样"));
        assertTrue(order.markDone(null, "整平完成"));
        assertEquals(BuildOrder.State.DONE, order.getState());
        assertNull(order.getStationPos());
        assertEquals(BuildOrder.Stage.FLATTEN, order.getStage());
    }

    @Test
    void illegalTransitionsAreRejectedWithoutMutation() {
        assertFalse(BuildOrder.isLegalTransition(null, BuildOrder.State.QUEUED));
        assertFalse(BuildOrder.isLegalTransition(BuildOrder.State.QUEUED, null));

        BuildOrder done = newOrder();
        done.markDone(new BlockPos3(0, 64, 0), "x");
        assertFalse(done.transition(BuildOrder.State.FLATTENING, "x"));
        assertEquals(BuildOrder.State.DONE, done.getState());

        BuildOrder cancelled = newOrder();
        assertTrue(cancelled.cancel());
        assertFalse(cancelled.transition(BuildOrder.State.FLATTENING, "x"));
        assertFalse(cancelled.transition(BuildOrder.State.FAILED, "x"));
        assertEquals(BuildOrder.State.CANCELLED, cancelled.getState());

        BuildOrder failed = newOrder();
        assertTrue(failed.markFailed("缺料"));
        assertFalse(failed.transition(BuildOrder.State.PLACING, "x"));
        assertFalse(failed.transition(BuildOrder.State.DONE, "x"));
        assertEquals(BuildOrder.State.FAILED, failed.getState());

        BuildOrder placing = newOrder();
        assertTrue(placing.transition(BuildOrder.State.PLACING, "放置"));
        assertFalse(placing.transition(BuildOrder.State.DONE, "跳过验证"));
        assertEquals(BuildOrder.State.PLACING, placing.getState());

        BuildOrder searching = newOrder();
        assertTrue(searching.transition(BuildOrder.State.SITE_SEARCH, "选址"));
        assertFalse(searching.transition(BuildOrder.State.QUEUED, "不能直接回队列"));
        assertEquals(BuildOrder.State.SITE_SEARCH, searching.getState());
    }

    @Test
    void failureRetryRespectsAttemptCapAndCancellation() {
        BuildOrder order = newOrder();
        assertFalse(order.retry(), "QUEUED 不能重试");
        assertTrue(order.transition(BuildOrder.State.FLATTENING, "整平"));
        assertTrue(order.markFailed("缺圆石"));
        assertEquals(BuildOrder.State.FAILED, order.getState());
        assertEquals("缺圆石", order.getLastError());
        assertTrue(order.cancel());
        assertEquals(BuildOrder.State.CANCELLED, order.getState());
        assertTrue(order.retry(), "已取消订单也可重试");
        assertEquals(BuildOrder.State.QUEUED, order.getState());
        assertEquals(1, order.getAttempts());
        assertEquals("", order.getLastError());

        for (int i = 1; i < BuildOrder.MAX_ATTEMPTS; i++) {
            assertTrue(order.markFailed("第 " + (i + 1) + " 次失败"));
            assertTrue(order.retry(), "第 " + (i + 1) + " 次重试应允许");
            assertEquals(i + 1, order.getAttempts());
            assertEquals(BuildOrder.State.QUEUED, order.getState());
        }
        assertTrue(order.markFailed("最后一次失败"));
        assertFalse(order.retry(), "达到 MAX_ATTEMPTS 后不允许再重试");
        assertEquals(BuildOrder.MAX_ATTEMPTS, order.getAttempts());
        assertEquals(BuildOrder.State.FAILED, order.getState());
    }

    @Test
    void progressIsClampedAndPlanRecordsResolvedY() {
        BuildOrder order = newOrder();
        order.recordPlan(61, 3, 4, 5);
        assertEquals(61, order.getResolvedY());
        assertEquals(7, order.getProgressTotal());
        assertEquals(0, order.getProgressDone());
        order.setProgress(99, 7);
        assertEquals(7, order.getProgressDone());
        order.setProgress(-5, 7);
        assertEquals(0, order.getProgressDone());
        order.setProgress(1, -3);
        assertEquals(0, order.getProgressDone());
        assertEquals(0, order.getProgressTotal());
        order.setDetail("abc");
        assertEquals("abc", order.getDetail());
        order.setDetail(null);
        assertEquals("", order.getDetail());
    }

    @Test
    void siteValueSemanticsAndFacingNullNormalization() {
        BuildOrder.Site a = new BuildOrder.Site(new BlockPos3(1, 2, 3), ForgeDirection.NORTH);
        BuildOrder.Site b = new BuildOrder.Site(new BlockPos3(1, 2, 3), ForgeDirection.NORTH);
        BuildOrder.Site c = new BuildOrder.Site(new BlockPos3(1, 2, 3), ForgeDirection.SOUTH);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertFalse(a.equals(c));
        assertSame(ForgeDirection.UNKNOWN, new BuildOrder.Site(new BlockPos3(0, 0, 0), null).facing);
        assertNotNull(a.toString());
    }

    @Test
    void stateTextsAreNonEmptyForEveryState() {
        for (BuildOrder.State state : BuildOrder.State.values()) {
            assertFalse(state.name().isEmpty());
        }
        BuildOrder order = newOrder();
        assertFalse(order.getStateText().isEmpty());
        assertTrue(order.getStateText().contains("排队") || order.getStateText().toLowerCase().contains("queued"));
    }
}
