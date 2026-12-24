package com.gtnhrts.rts.test.core.module.health;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.core.module.health.*;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import com.gtnhrts.rts.test.core.module.health.testkit.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModuleHealthMonitorTest {
    @Test
    void mapsStatesMergesChecksIsolatesThrowablesAndIsIdempotentPerTick() {
        ModuleId core = new ModuleId("core");
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        ModuleId unknown = new ModuleId("unknownmod");
        ModuleId unavailable = new ModuleId("unavailablemod");
        ModuleId failed = new ModuleId("failedmod");
        ModuleId loading = new ModuleId("loadingmod");
        FakeModuleHealthControl control = new FakeModuleHealthControl()
                .put(core, ModuleState.ENABLED).put(alpha, ModuleState.ENABLED)
                .put(beta, ModuleState.DISABLED).put(unknown, ModuleState.DISCOVERED)
                .put(unavailable, "1.0", ModuleState.UNAVAILABLE, "RTS-MOD-003", "rts.core.module.optionalMissing")
                .put(failed, "1.0", ModuleState.FAILED, "RTS-MOD-004", "rts.core.module.installFailed")
                .put(loading, ModuleState.LOADING);
        FakeSink sink = new FakeSink();
        List<ModuleHealthChange> changes = new ArrayList<>();
        ModuleHealthMonitor monitor = new ModuleHealthMonitor(control, HealthPolicy.standard(),
                new ModuleHealthDiagnostics(sink, Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC),
                        HealthPolicy.standard()), changes::add);
        HealthCheck[] active = new HealthCheck[1];
        active[0] = new HealthCheck() {
            @Override public String id() { return "alpha.probe"; }
            @Override public boolean appliesTo(ModuleStatus status) { return status.id().equals(alpha); }
            @Override public HealthCheckResult check(ModuleStatus status, long tick) {
                if (tick == 30) throw new IllegalStateException("sensor offline");
                if (tick == 10) return HealthCheckResult.degraded("RTS-MOD-011", "rts.core.module.healthDegraded",
                        List.of("recipe.search"), List.of("latency=900"));
                return HealthCheckResult.healthy();
            }
        };
        List<ModuleStatus> input = control.statuses();
        List<ModuleHealth> first = monitor.evaluate(input, List.of(active[0]), 10);
        ModuleHealthView view1 = monitor.view();
        assertEquals(1, view1.revision());
        ModuleHealth a1 = view1.find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.DEGRADED, a1.level());
        assertEquals("RTS-MOD-011", a1.reasonCode());
        assertEquals(List.of("recipe.search"), a1.degradedCapabilities());
        assertEquals(List.of("latency=900"), a1.evidence());
        assertEquals(10, a1.sinceTick());
        assertEquals(1, a1.revision());
        assertEquals(first, monitor.evaluate(input, List.of(active[0]), 10));
        assertEquals(view1.revision(), monitor.view().revision());
        assertEquals(input.size(), changes.size());
        assertTrue(changes.stream().anyMatch(c -> c.id().equals(alpha)
                && c.previousLevel() == ModuleHealthLevel.UNKNOWN && c.currentLevel() == ModuleHealthLevel.DEGRADED));
        assertEquals(ModuleHealthLevel.STOPPED, view1.find(beta).orElseThrow().level());
        assertEquals(ModuleHealthLevel.UNKNOWN, view1.find(unknown).orElseThrow().level());
        assertEquals(ModuleHealthLevel.UNAVAILABLE, view1.find(unavailable).orElseThrow().level());
        assertEquals("RTS-MOD-003", view1.find(unavailable).orElseThrow().reasonCode());
        assertEquals(ModuleHealthLevel.FAILED, view1.find(failed).orElseThrow().level());
        assertEquals(ModuleHealthLevel.UNKNOWN, view1.find(loading).orElseThrow().level());
        assertEquals(ModuleHealthLevel.HEALTHY, view1.find(core).orElseThrow().level());
        monitor.evaluate(input, List.of(active[0]), 20);
        ModuleHealth recovered = monitor.view().find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.HEALTHY, recovered.level());
        assertEquals(2, recovered.revision());
        assertEquals(20, recovered.sinceTick());
        assertEquals(1, sink.count("RTS-MOD-007"));
        monitor.evaluate(input, List.of(active[0]), 30);
        ModuleHealth failedCheck = monitor.view().find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.DEGRADED, failedCheck.level());
        assertEquals("RTS-MOD-007", failedCheck.reasonCode());
        assertTrue(failedCheck.evidence().stream().anyMatch(e -> e.contains("alpha.probe")));
        assertEquals(ModuleState.ENABLED, failedCheck.state());
    }
    @Test
    void failureWindowExpiresOldFailuresAndUsesBoundedEvidence() {
        ModuleId alpha = new ModuleId("alpha");
        FakeModuleHealthControl control = new FakeModuleHealthControl().put(alpha, ModuleState.ENABLED);
        ModuleHealthMonitor monitor = new ModuleHealthMonitor(control, HealthPolicy.standard());
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 100);
        assertEquals(ModuleHealthLevel.DEGRADED, monitor.view().find(alpha).orElseThrow().level());
        monitor.reportFailure(alpha, "RTS-MOD-007", "rts.core.module.runtimeFailure", 200);
        assertEquals(ModuleHealthLevel.DEGRADED, monitor.view().find(alpha).orElseThrow().level());
        monitor.evaluate(control.statuses(), List.of(), 1400);
        ModuleHealth one = monitor.view().find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.DEGRADED, one.level());
        assertTrue(one.evidence().contains("failureCount=1"));
        monitor.evaluate(control.statuses(), List.of(), 1401);
        ModuleHealth expired = monitor.view().find(alpha).orElseThrow();
        assertEquals(ModuleHealthLevel.HEALTHY, expired.level());
        assertEquals(1401, expired.sinceTick());
    }
}
