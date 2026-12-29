package com.gtnhrts.building.power;

import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** S4 P2：电源安培预占表（多 ticket 不重复占额、上限、过期、续期、DONE 永久额度、维度隔离）。 */
class PowerReservationRegistryTest {
    private static final BlockPos3 SRC = new BlockPos3(0, 0, 0);
    private static final BlockPos3 SRC2 = new BlockPos3(5, 0, 0);
    private static final long NOW = 1_000_000L;
    private static final long TTL = 60_000L;

    @Test
    void reserveCountsAndExcludesOwnTicket() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("sp_World", 0, "t1", SRC, 2, NOW + TTL, NOW));
        assertEquals(2, r.reservedByOthers("sp_World", 0, SRC, "t2", NOW));
        assertEquals(0, r.reservedByOthers("sp_World", 0, SRC, "t1", NOW), "自己的预占不算外部占用");
        Map<BlockPos3, Integer> forT2 = r.reservedMap("sp_World", 0, "t2", NOW);
        assertEquals(Collections.singletonMap(SRC, 2), forT2);
        assertTrue(r.reservedMap("sp_World", 0, "t1", NOW).isEmpty(), "规划时排除自己的旧预占");
        assertEquals(1, r.entriesFor("t1", NOW).size());
        assertTrue(r.entriesFor("t2", NOW).isEmpty());
    }

    @Test
    void ownReservationIsReplacedNotAdded() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("w", 0, "t1", SRC, 3, NOW + TTL, NOW));
        assertTrue(r.reserve("w", 0, "t1", SRC, 1, NOW + TTL, NOW));
        assertEquals(1, r.reservedByOthers("w", 0, SRC, "other", NOW));
        assertEquals(1, r.entriesFor("t1", NOW).size());
        // 同一 ticket 在不同电源上的预占互不影响
        assertTrue(r.reserve("w", 0, "t1", SRC2, 2, NOW + TTL, NOW));
        assertEquals(2, r.reservedByOthers("w", 0, SRC2, "other", NOW));
        assertEquals(2, r.entriesFor("t1", NOW).size());
    }

    @Test
    void capacityRejectsOtherTicketButAllowsOwnReplacement() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("w", 0, "t1", SRC, 2, NOW + TTL, 4, NOW));
        // 4A 的源：t1 已占 2A → t2 再占 3A 会超（2+3=5>4）
        assertFalse(r.reserve("w", 0, "t2", SRC, 3, NOW + TTL, 4, NOW));
        assertEquals(0, r.entriesFor("t2", NOW).size());
        assertEquals(2, r.reservedByOthers("w", 0, SRC, "t2", NOW));
        // 2A 可以（恰好 4A）
        assertTrue(r.reserve("w", 0, "t2", SRC, 2, NOW + TTL, 4, NOW));
        assertEquals(4, r.reservedByOthers("w", 0, SRC, "t3", NOW));
        // t1 自己续/改额不是新增（替换 2A → 3A，2+3=5>4 应被拒，且旧 2A 保留）
        assertFalse(r.reserve("w", 0, "t1", SRC, 3, NOW + TTL, 4, NOW));
        assertEquals(2, r.reservedByOthers("w", 0, SRC, "t2", NOW));
        assertTrue(r.reserve("w", 0, "t1", SRC, 1, NOW + TTL, 4, NOW));
        assertEquals(3, r.reservedByOthers("w", 0, SRC, "t3", NOW));
        // 参数无效 → false
        assertFalse(r.reserve("w", 0, "t1", SRC, 0, NOW + TTL, 0, NOW));
        assertFalse(r.reserve("w", 0, null, SRC, 1, NOW + TTL, 0, NOW));
    }

    @Test
    void expiryDropsStaleEntriesAndRefreshExtendsThem() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("w", 0, "t1", SRC, 2, NOW + TTL, NOW));
        assertTrue(r.reserve("w", 0, "t2", SRC2, 1, NOW + TTL, NOW));
        r.refresh("t1", NOW + 2 * TTL);
        assertEquals(1, r.expire(NOW + TTL + 1), "只有 t2 过期");
        assertEquals(0, r.reservedByOthers("w", 0, SRC2, "t1", NOW + TTL + 1));
        assertEquals(2, r.reservedByOthers("w", 0, SRC, "t2", NOW + TTL + 1));
        assertEquals(0, r.expire(NOW + TTL + 1));
        // t1 续期到 NOW + 2*TTL；在恰好 NOW + 2*TTL 时过期（expiresAt <= now）
        assertEquals(1, r.expire(NOW + 2 * TTL));
        assertEquals(0, r.expire(NOW + 2 * TTL + 1));
        assertEquals(0, r.reservedByOthers("w", 0, SRC, "x", NOW + 2 * TTL + 1));
        // 过期后同一 ticket 可以重新预占
        assertTrue(r.reserve("w", 0, "t1", SRC, 4, NOW + 3 * TTL, 4, NOW + 2 * TTL + 2));
        assertEquals(4, r.reservedByOthers("w", 0, SRC, "x", NOW + 2 * TTL + 2));
    }

    @Test
    void commitTurnsReservationIntoPermanentUsedCapacityUntilReleased() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("w", 0, "done", SRC, 2, NOW + TTL, 4, NOW));
        r.commit("done");
        long farFuture = NOW + 100L * TTL;
        assertEquals(0, r.expire(farFuture), "已提交的额度不因过期消失");
        assertEquals(2, r.reservedByOthers("w", 0, SRC, "new", farFuture));
        assertEquals(0, r.reservedByOthers("w", 0, SRC, "done", farFuture));
        // 新 ticket 只能拿剩下的 2A
        assertFalse(r.reserve("w", 0, "new", SRC, 3, NOW + 2 * TTL, 4, NOW));
        assertTrue(r.reserve("w", 0, "new", SRC, 2, NOW + 200 * TTL, 4, NOW));
        // refresh 不影响已提交的额度
        r.refresh("done", NOW);
        assertTrue(r.entriesFor("done", farFuture).get(0).committed);
        assertEquals(1, r.release("done"));
        assertEquals(2, r.reservedByOthers("w", 0, SRC, "x", farFuture));
        assertEquals(0, r.entriesFor("done", farFuture).size());
    }

    @Test
    void releaseRemovesAllEntriesOfTicket() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        r.reserve("w", 0, "t1", SRC, 1, NOW + TTL, NOW);
        r.reserve("w", 0, "t1", SRC2, 2, NOW + TTL, NOW);
        r.reserve("w", 0, "t2", SRC, 1, NOW + TTL, NOW);
        assertEquals(2, r.release("t1"));
        assertEquals(1, r.reservedByOthers("w", 0, SRC, "x", NOW), "只释放目标 ticket 的");
        assertEquals(0, r.reservedByOthers("w", 0, SRC2, "x", NOW));
        assertEquals(0, r.release("t1"));
        assertEquals(1, r.size(NOW));
        r.clear();
        assertEquals(0, r.size(NOW));
    }

    @Test
    void worldAndDimensionAreIsolated() {
        PowerReservationRegistry r = new PowerReservationRegistry();
        assertTrue(r.reserve("w1", 0, "t1", SRC, 2, NOW + TTL, NOW));
        assertEquals(0, r.reservedByOthers("w1", 1, SRC, "x", NOW));
        assertEquals(0, r.reservedByOthers("w1", -1, SRC, "x", NOW));
        assertEquals(0, r.reservedByOthers("w2", 0, SRC, "x", NOW));
        assertEquals(2, r.reservedByOthers("w1", 0, SRC, "x", NOW));
        assertTrue(r.reservedMap("w2", 0, null, NOW).isEmpty());
        assertTrue(r.reserve("w1", 1, "t1", SRC, 4, NOW + TTL, NOW), "同 ticket 在不同维度独立");
        assertEquals(4, r.reservedByOthers("w1", 1, SRC, "x", NOW));
        assertEquals(2, r.reservedByOthers("w1", 0, SRC, "x", NOW));
        r.release("t1");
        assertEquals(0, r.size(NOW));
    }
}
