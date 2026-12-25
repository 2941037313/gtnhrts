package com.gtnhrts.compat;

import com.gtnhrts.world.WorkChunks;
import com.gtnhrts.world.WorkRange;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ClaimSyncTest {
    private final ClaimSync sync = new ClaimSync();
    private final WorkChunks source = WorkChunks.following(WorkRange.SEVEN).withClaims(Set.of());
    private final ClaimSync.Window view = new ClaimSync.Window(-1, -3, 7, 9);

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
        assertSame(source, sync.receive(5).source);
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
}
