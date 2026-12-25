package com.gtnhrts.rts.architect.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.architect.build.place.InteractionPlacementBridge;
import com.gtnhrts.rts.api.build.BlockIdentity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Minecraft-test-source boundary probe. P091 ships no real placement adapter; this test verifies
 * the injected bridge is fail-closed rather than claiming a synthetic action is a real MC result.
 * Real MC placement/readback requires the host bridge (NEED_CONTRACT_CHANGE) and is not asserted here.
 */
final class PlacementTest {
    @Test
    void noRealBridgeShipsInP091AndDefaultBatchIsFailClosed() {
        assertTrue(InteractionPlacementBridge.class.isInterface());
        InteractionPlacementBridge absent = new InteractionPlacementBridge() {
            public boolean supports(com.gtnhrts.rts.api.build.CellAction action) { return false; }
            public Dispatch submit(com.gtnhrts.rts.architect.build.place.PlacementRequest request) { return new Dispatch(false, "RTS-BLD-032", Map.of("reason", "noRealBridge")); }
            public Readback readback(com.gtnhrts.rts.architect.build.place.PlacementRequest request) { return new Readback(false, null, Map.of()); }
        };
        var batch = absent.submitBatch(List.of());
        assertFalse(batch.batchAvailable()); assertEquals("RTS-BLD-032", batch.code()); assertTrue(batch.cells().isEmpty());
        assertFalse(absent.supports(com.gtnhrts.rts.api.build.CellAction.PLACE));
        assertEquals(new BlockIdentity("air", 0, null), new BlockIdentity("air", 0, null));
        // Real MC/unified-instruction readback is not available in P091; no APPLIED is fabricated here.
    }
}
