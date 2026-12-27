package com.gtnhrts.compat;

import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkRange;
import cpw.mods.fml.relauncher.Side;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClaimSyncTest {
    private final ClaimSync sync = new ClaimSync();
    private final WorkChunks source = WorkChunks.following(WorkRange.SEVEN).withClaims(Set.of());
    private final ClaimSync.Window view = new ClaimSync.Window(-1, -3, 7, 9);

    @Test void serverUtilitiesAloneEnablesBothClientHooks() {
        var expected = List.of("claims.MixinClaimRequest", "claims.MixinClaimUpdate",
                "claims.MixinClaimMarker", "claims.MixinClaimChange");
        var installed = Set.of("serverutilities");
        assertEquals(expected, GtnhRtsLateMixinLoader.selectMixins(installed, Side.CLIENT));
        assertEquals(expected, GtnhRtsLateMixinLoader.selectMixins(Set.of("serverutilities", "navigator"), Side.CLIENT));
        assertTrue(GtnhRtsLateMixinLoader.selectMixins(Set.of("navigator"), Side.CLIENT).isEmpty());
        assertTrue(GtnhRtsLateMixinLoader.selectMixins(installed, Side.SERVER).isEmpty());
    }

    @Test void onlyTeamMembersInTheRequestedDimensionAndWindowContribute() {
        var reply = new ClaimSync.Snapshot(source, view);
        reply.include(false, -1, 0, 0);
        reply.include(true, 0, -3, 7);
        reply.include(true, -1, -13, 7);
        reply.include(true, -1, 6, 17);
        reply.include(true, -1, Integer.MAX_VALUE, 7);
        reply.include(true, -1, -12, 16);
        reply.include(true, -1, -12, 16);
        reply.include(true, -1, 6, -2);
        assertEquals(Set.of(new WorkChunks.Cell(-12, 16), new WorkChunks.Cell(6, -2)), reply.cells);
    }

    @Test void nativeMapPansAndSingleChunkEditsCannotReplaceTheWorkArea() {
        assertFalse(sync.requested(-3, -3, 7, 7, 1));
        sync.start(source, view);
        assertTrue(sync.requested(-12, 6, -2, 16, 2));
        sync.end();
        assertFalse(sync.requested(-12, 6, -2, 16, 3));
        assertNull(sync.receive(4));
        assertSame(source, sync.receive(5).source());
        assertNull(sync.receive(6));
        assertNull(sync.receive(7));
    }

    @Test void resetsAndTimeoutsDiscardResponsesFromAnotherWorld() {
        sync.start(source, view);
        assertTrue(sync.requested(-12, 6, -2, 16, 1));
        assertNull(sync.receive(31_000));
        assertTrue(sync.requested(-12, 6, -2, 16, 31_001));
        sync.reset();
        assertNull(sync.receive(31_002));
    }

    @Test void latePacketsAreNotMatchedToANewWorldAtTheSameCoordinates() {
        sync.requested(-3, -3, 7, 7, 0); // 首次客户端 tick 前地图已经发出请求。
        send(1);
        sync.reset();
        sync.reset(); // 切维度时可能有多个重置入口。
        assertTrue(sync.due(view, 2));
        send(2);
        assertNull(sync.receive(3));
        assertNull(sync.receive(4));
        assertSame(source, sync.receive(5).source());
    }

    @Test void onlyLoadedCellsStayUsableAndUnloadingDoesNotRequireAnotherPacket() {
        var reply = new ClaimSync.Snapshot(source, view);
        WorkChunks.Cell first = new WorkChunks.Cell(-12, 16);
        WorkChunks.Cell second = new WorkChunks.Cell(6, -2);
        reply.include(true, -1, first.x(), first.z());
        reply.include(true, -1, second.x(), second.z());
        var initial = reply.changedCells(view, first::equals);
        assertEquals(Set.of(first), initial);
        assertNull(reply.changedCells(view, first::equals));
        assertEquals(Set.of(first, second), reply.changedCells(view, ignored -> true));
        assertEquals(Set.of(first), initial);
        var moved = new ClaimSync.Window(-1, 6, -2, 2);
        assertEquals(Set.of(second), reply.changedCells(moved, ignored -> true));
        assertEquals(Set.of(), reply.changedCells(moved, ignored -> false));
        assertNull(reply.changedCells(new ClaimSync.Window(0, -3, 7, 9), ignored -> true));
        assertEquals(Set.of(first, second), reply.changedCells(view, ignored -> true));
    }

    @Test void refreshIsRateLimitedAndUnansweredQueriesDoNotAccumulate() {
        var moved = new ClaimSync.Window(-1, -4, 7, 9);
        assertTrue(sync.due(view, 0));
        send(1);
        assertFalse(sync.due(moved, 5_500));
        assertFalse(sync.due(view, ClaimSync.REQUEST_TIMEOUT_MS));
        assertFalse(sync.due(view, ClaimSync.REQUEST_TIMEOUT_MS + 1));
        assertTrue(sync.waitingForMarker());
        int marker = sync.nextMarker(30_001);
        assertNotEquals(0, marker);
        assertNull(sync.receive(30_002));
        assertNull(sync.receive(30_003));
        assertEquals(0, sync.nextMarker(60_000));
        int replacement = sync.nextMarker(60_001);
        assertNotEquals(marker, replacement);
        assertTrue(sync.confirmMarker(ClaimSync.MARKER_X, marker));
        assertTrue(sync.waitingForMarker());
        assertFalse(sync.confirmMarker(13, replacement));
        assertFalse(sync.confirmMarker(ClaimSync.MARKER_X, replacement + 1));
        assertFalse(sync.due(view, 60_002));
        assertTrue(sync.confirmMarker(ClaimSync.MARKER_X, replacement));
        assertFalse(sync.waitingForMarker());
        assertTrue(sync.due(view, 60_003));
        send(60_003);
        assertSame(source, sync.receive(60_004).source());
    }

    @Test void twoEditsAndATimeoutCannotTurnALateReplyIntoANewAuthorization() {
        send(0);
        sync.invalidate();
        send(2_000);
        sync.invalidate();
        send(4_000);
        assertFalse(sync.due(view, 30_000));
        int marker = sync.nextMarker(30_000);
        assertNotEquals(0, marker);
        assertNull(sync.receive(30_001));
        assertNull(sync.receive(30_002)); // 第二个旧答复也不能被错当作第三个请求的答复。
        assertNull(sync.receive(30_003));
        assertFalse(sync.requested(1, 1, 1, 1, 30_004)); // 标记之后的地图平移。
        assertTrue(sync.confirmMarker(ClaimSync.MARKER_X, marker));
        assertTrue(sync.due(view, 30_005));
        send(30_005);
        assertNull(sync.receive(30_006));
        assertSame(source, sync.receive(30_007).source());
    }

    @Test void excessUnansweredMapRequestsCannotShiftNewRepliesOrAccumulate() {
        for (int i = 0; i < 300; i++) assertFalse(sync.requested(1, 1, 1, 1, i));
        assertTrue(sync.waitingForMarker());
        int marker = sync.nextMarker(300);
        sync.reset();
        assertNull(sync.receive(301));
        assertTrue(sync.confirmMarker(ClaimSync.MARKER_X, marker));
        assertTrue(sync.due(view, 302));
        send(302);
        assertSame(source, sync.receive(303).source());
        assertEquals(0, sync.nextMarker(30_000));
    }

    @Test void movementIsRateLimitedAndAReplyExpiresTenSecondsAfterReceipt() {
        var moved = new ClaimSync.Window(-1, -4, 7, 9);
        send(12_000);
        var reply = sync.receive(12_120);
        assertNotNull(reply);
        assertFalse(sync.due(moved, 13_999));
        assertTrue(sync.due(moved, 14_000));
        assertFalse(sync.due(view, 14_000));
        assertTrue(sync.due(view, 17_000));
        assertFalse(reply.expired(21_999));
        assertFalse(reply.expired(22_119));
        assertTrue(reply.expired(22_120));
    }

    @Test void editingClaimsDiscardsOldRepliesAndResyncsWithoutWaitingForTheNextPeriodicRefresh() {
        send(1);
        sync.invalidate(); // 进入领地编辑，撤销等待中的旧查询。
        assertFalse(sync.requested(-3, -3, 7, 7, 500)); // 编辑单个区块产生的原生查询。
        sync.invalidate(); // 关图后，尚未收到上述两个答复。
        assertFalse(sync.due(view, 1_000));
        assertTrue(sync.due(view, 2_001));
        send(2_001);
        assertNull(sync.receive(2_002));
        assertNull(sync.receive(2_003));
        assertSame(source, sync.receive(2_004).source());
    }

    @Test void newConnectionDropsOldRequestsAndAbandonedMarkersButDimensionSwitchesDoNot() {
        send(1);
        sync.newConnection();
        send(2);
        assertSame(source, sync.receive(3).source());
        send(4);
        assertFalse(sync.due(view, 31_000));
        int marker = sync.nextMarker(31_000);
        sync.newConnection();
        assertTrue(sync.due(view, 31_001));
        send(31_001);
        assertTrue(sync.confirmMarker(ClaimSync.MARKER_X, marker));
        assertSame(source, sync.receive(31_002).source());
        assertNull(sync.receive(31_003));
    }

    @Test void slowResponsesSurviveLocalChunkChangesAndRemainBoundedByTheRequestDeadline() {
        send(0);
        WorkChunks populated = source.withClaims(Set.of(new WorkChunks.Cell(-3, 7)));
        sync.advanceRange(source, populated);
        assertFalse(sync.due(view, 12_000));
        assertFalse(sync.waitingForMarker());
        var reply = sync.receive(12_000);
        assertSame(populated, reply.source());
        assertFalse(reply.expired(21_999));
        assertTrue(reply.expired(22_000));
        send(22_000);
        sync.advanceRange(source, populated);
        sync.advanceRange(populated, source);
        var late = sync.receive(50_000);
        assertSame(source, late.source());
        assertFalse(late.expired(51_999));
        assertTrue(late.expired(52_000));
    }

    private void send(long now) {
        sync.start(source, view);
        assertTrue(sync.requested(-12, 6, -2, 16, now));
        sync.end();
    }
}
