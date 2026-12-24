package com.gtnhrts.rts.test.core.module.health;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.core.module.health.*;
import com.gtnhrts.rts.test.core.module.health.testkit.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModuleDegradeQuarantineTest {
    @Test
    void degradedFailuresReachThresholdQuarantineOnceAndKeepOtherModulesHealthy() {
        ModuleId core = new ModuleId("core");
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        FakeModuleHealthControl control = new FakeModuleHealthControl()
                .put(core, ModuleState.ENABLED).put(alpha, ModuleState.ENABLED).put(beta, ModuleState.ENABLED);
        FakeSink sink = new FakeSink();
        HealthPolicy policy = HealthPolicy.standard();
        assertEquals(3, policy.failureThreshold());
        assertEquals(1200, policy.failureWindowTicks());
        assertEquals(1200, policy.diagnosticCooldownTicks());
        assertEquals(8, policy.maxEvidence());
        assertTrue(policy.quarantineOnThreshold());
        ModuleHealthMonitor monitor = new ModuleHealthMonitor(control, policy,
                new ModuleHealthDiagnostics(sink, Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), policy));
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 10);
        assertEquals(ModuleHealthLevel.DEGRADED, monitor.view().find(alpha).orElseThrow().level());
        assertTrue(control.calls().isEmpty());
        assertEquals(0, sink.count("RTS-MOD-007"));
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 20);
        assertEquals(ModuleHealthLevel.DEGRADED, monitor.view().find(alpha).orElseThrow().level());
        assertEquals(0, control.calls().size());
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 30);
        ModuleHealth failed = monitor.view().find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.FAILED, failed.level());
        assertEquals("RTS-MOD-007", failed.reasonCode());
        assertEquals(List.of("quarantine:alpha:RTS-MOD-007"), control.calls());
        assertEquals(1, sink.count("RTS-MOD-007"));
        assertEquals(ModuleState.FAILED, control.statuses().stream().filter(s -> s.id().equals(alpha)).findFirst().orElseThrow().state());
        assertEquals(ModuleHealthLevel.HEALTHY, monitor.view().find(beta).orElseThrow().level());
        assertEquals(ModuleHealthLevel.HEALTHY, monitor.view().find(core).orElseThrow().level());
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 40);
        assertEquals(1, control.calls().size());
        assertEquals(1, sink.count("RTS-MOD-007"));
        assertEquals("RTS-MOD-007", monitor.view().find(alpha).orElseThrow().reasonCode());
    }
    @Test
    void invalidPolicyArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new HealthPolicy(0, 1, 1, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new HealthPolicy(1, 0, 1, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new HealthPolicy(1, 1, 0, 1, true));
        assertThrows(IllegalArgumentException.class, () -> new HealthPolicy(1, 1, 1, 0, true));
        assertThrows(IllegalArgumentException.class, () -> new HealthCheckResult(ModuleHealthLevel.STOPPED, "RTS-MOD-007", "k", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new HealthCheckResult(ModuleHealthLevel.DEGRADED, "", "k", List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new HealthCheckResult(ModuleHealthLevel.HEALTHY, "", "k", List.of(),
                Collections.nCopies(65, "x")));
    }
}
