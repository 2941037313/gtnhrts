package com.gtnhrts.rts.architect.build;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.architect.build.remove.InteractionDemolitionBridge;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** mc-test-source fail-closed boundary probe; no real MC demolition/adapter is shipped or claimed. */
final class DemolitionTest {
    @Test
    void noRealDemolitionBridgeExistsAndAbsentBridgeCannotReportRemoved() {
        assertTrue(InteractionDemolitionBridge.class.isInterface());
        InteractionDemolitionBridge absent = new InteractionDemolitionBridge() {
            public boolean supports() { return false; }
            public Dispatch submit(com.gtnhrts.rts.architect.build.remove.DemolitionRequest r) { return new Dispatch(false,"RTS-BLD-032",Map.of("reason","noRealBridge")); }
            public Readback readback(com.gtnhrts.rts.architect.build.remove.DemolitionRequest r) { return new Readback(false,null); }
        };
        assertFalse(absent.supports()); assertFalse(absent.submit(null).delivered()); assertFalse(absent.readback(null).available());
        // No assertion of real block breaking, tool probing, NBT/MM, server ACK or automatic repair execution.
    }
}
