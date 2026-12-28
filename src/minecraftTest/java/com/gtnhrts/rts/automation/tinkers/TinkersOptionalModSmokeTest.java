package com.gtnhrts.rts.automation.tinkers;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * MC-classpath smoke lives in src/minecraftTest by P075 §3 so it runs in the R2 test task. It uses
 * reflection only (no TConstruct compile imports) and only asserts the optional-mod fail-closed
 * behavior; real Tinkers tool/part/station integration is P147 manual work.
 */
final class TinkersOptionalModSmokeTest {
    @Test
    void absentTinkersOnTheMcClasspathDoesNotCrashOrFabricateRecipes() {
        TinkersReflectiveProbe.ProbeResult probe = new TinkersReflectiveProbe(
                TinkersOptionalModSmokeTest.class.getClassLoader()).probe();
        assertNotEquals(TinkersStatus.AVAILABLE, probe.status(),
                "this build has no TConstruct jar; an AVAILABLE result would be unverified");
        assertFalse(probe.definitionsVerified());
        assertTrue(TinkersDiagnostics.isStableKey(probe.diagnosticKey()));

        TinkersPlanner.Context context = new TinkersPlanner.Context(probe.status(), List.of(), List.of(),
                TinkersStock.empty(), List.of(), 0L);
        TinkersPlan plan = TinkersPlanner.plan(new TinkersJobRequest("", "pickaxe", ToolOperation.BUILD_NEW,
                "", "", "", true), context);
        assertEquals(TinkersPlan.Status.UNAVAILABLE, plan.status());
        assertTrue(plan.steps().isEmpty());
    }
}
