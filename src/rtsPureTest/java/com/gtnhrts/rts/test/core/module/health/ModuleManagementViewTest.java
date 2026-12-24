package com.gtnhrts.rts.test.core.module.health;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.data.*;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.core.module.health.*;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import com.gtnhrts.rts.test.core.module.health.testkit.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModuleManagementViewTest {
    @Test
    void facadeProjectsReadOnlyViewCoordinatesDisableEnableRetentionAndDiagnostics() {
        ModuleId core = new ModuleId("core");
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        ModuleId gamma = new ModuleId("gamma");
        ModuleId delta = new ModuleId("delta");
        FakeModuleHealthControl control = new FakeModuleHealthControl()
                .put(core, ModuleState.ENABLED).put(alpha, ModuleState.ENABLED).put(beta, ModuleState.DISABLED)
                .put(gamma, "1.0", ModuleState.FAILED, "RTS-MOD-007", "rts.core.module.runtimeFailure")
                .put(delta, "1.0", ModuleState.UNAVAILABLE, "RTS-MOD-003", "rts.core.module.optionalMissing");
        FakeSink sink = new FakeSink();
        Clock clock = Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC);
        FakePendingWorkProbe probe = new FakePendingWorkProbe();
        FakeQuiescer quiescer = new FakeQuiescer();
        FakeDataInventory inventory = new FakeDataInventory().put(alpha,
                new ModuleDataRef(new DataKey(ScopeId.solo("World"), DataKey.NO_DIMENSION, "queue", "main"),
                        "solo/s_world-a9ad702b/queue/main.rtsd", true, false, false, "CURRENT"));
        ModuleManagementService service = new ModuleManagementService(control, HealthPolicy.standard(), sink, clock,
                probe, quiescer, inventory);
        service.registerCheck(new HealthCheck() {
            @Override public String id() { return "alpha.degrade"; }
            @Override public boolean appliesTo(ModuleStatus status) { return status.id().equals(alpha); }
            @Override public HealthCheckResult check(ModuleStatus status, long tick) {
                return HealthCheckResult.degraded("RTS-MOD-011", "rts.core.module.healthDegraded",
                        List.of("search"), List.of("slow"));
            }
        });
        assertThrows(IllegalArgumentException.class, () -> service.registerCheck(new HealthCheck() {
            @Override public String id() { return "alpha.degrade"; }
            @Override public HealthCheckResult check(ModuleStatus status, long tick) { return HealthCheckResult.healthy(); }
        }));
        service.onTick(10);
        ModuleManagementView first = service.view();
        assertTrue(first.revision() > 0);
        assertEquals(10, first.observedAtTick());
        assertEquals(5, first.health().size());
        assertEquals(ModuleHealthLevel.DEGRADED, first.health().stream().filter(h -> h.id().equals(alpha)).findFirst().orElseThrow().level());
        assertEquals(ModuleHealthLevel.STOPPED, first.health().stream().filter(h -> h.id().equals(beta)).findFirst().orElseThrow().level());
        assertEquals(ModuleHealthLevel.FAILED, first.health().stream().filter(h -> h.id().equals(gamma)).findFirst().orElseThrow().level());
        assertEquals(ModuleHealthLevel.UNAVAILABLE, first.health().stream().filter(h -> h.id().equals(delta)).findFirst().orElseThrow().level());
        long revision = first.revision();
        service.onTick(10);
        assertEquals(revision, service.view().revision());
        assertThrows(UnsupportedOperationException.class, () -> first.health().add(first.health().get(0)));
        assertThrows(UnsupportedOperationException.class, () -> first.restartRequired().add(alpha));
        assertThrows(UnsupportedOperationException.class, () -> first.retention().add(null));

        ModuleRetentionStatus retention = service.refreshRetention(alpha, 11);
        assertTrue(retention.retained());
        assertTrue(service.view().retention().contains(retention));
        assertTrue(service.view().revision() > revision);
        revision = service.view().revision();

        ModuleDisableOutcome coreDenied = service.requestDisable(core, 12);
        assertFalse(coreDenied.accepted());
        assertEquals("RTS-MOD-010", coreDenied.code());
        assertEquals(ModuleState.ENABLED, coreDenied.state());
        assertTrue(control.calls().stream().noneMatch(c -> c.startsWith("disable:core")));
        assertFalse(coreDenied.restartRequired());
        ModuleDisableOutcome disabled = service.requestDisable(alpha, 13);
        assertTrue(disabled.accepted());
        assertEquals(ModuleState.DISABLED, disabled.state());
        assertNull(disabled.code());
        assertTrue(disabled.dataRetained());
        assertEquals(ModuleHealthLevel.STOPPED,
                service.view().health().stream().filter(h -> h.id().equals(alpha)).findFirst().orElseThrow().level());
        assertTrue(service.view().revision() > revision);

        ModuleDisableOutcome enabled = service.requestEnable(beta, 14);
        assertTrue(enabled.accepted());
        assertTrue(enabled.restartRequired());
        assertEquals(ModuleState.DISABLED, enabled.state());
        assertEquals(List.of("beta=true"), control.configWrites());
        assertTrue(service.view().restartRequired().contains(beta));
        ModuleDisableOutcome repeat = service.requestEnable(beta, 15);
        assertTrue(repeat.accepted());
        assertTrue(repeat.restartRequired());
        assertEquals(List.of("beta=true"), control.configWrites());
        ModuleDisableOutcome already = service.requestEnable(core, 16);
        assertFalse(already.accepted());
        assertEquals("RTS-MOD-010", already.code());
        control.failEnableConfig = true;
        ModuleDisableOutcome configFailed = service.requestEnable(gamma, 17);
        assertFalse(configFailed.accepted());
        assertEquals("RTS-MOD-006", configFailed.code());
        assertEquals(ModuleState.FAILED, configFailed.state());
        assertFalse(service.view().restartRequired().contains(gamma));
        assertEquals(1, sink.count("RTS-MOD-006"));
        assertEquals("rts.core.module.enableConfigFailed", sink.events().get(sink.events().size() - 1).fields().get("messageKey"));

        service.reportRuntimeFailure(delta, "RTS-MOD-007", 18);
        assertTrue(service.view().revision() > revision);
        ModuleManagementView last = service.view();
        assertEquals(ModuleHealthLevel.UNAVAILABLE, last.health().stream().filter(h -> h.id().equals(delta)).findFirst().orElseThrow().level());
        assertEquals(18, last.observedAtTick());
        service.onTick(19);
        assertTrue(service.view().revision() >= last.revision());
    }

    @Test
    void coreEnableIsAlwaysDeniedWithoutConfigWriteForEveryNonEnabledState() {
        for (ModuleState state : List.of(ModuleState.FAILED, ModuleState.DISABLED, ModuleState.UNAVAILABLE)) {
            ModuleId core = new ModuleId("core");
            FakeModuleHealthControl control = new FakeModuleHealthControl()
                    .put(core, "1.0.0", state, "RTS-MOD-007", "rts.core.module.runtimeFailure");
            FakeSink sink = new FakeSink();
            ModuleManagementService service = new ModuleManagementService(control, HealthPolicy.standard(), sink,
                    Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), new FakePendingWorkProbe(),
                    new FakeQuiescer(), new FakeDataInventory());
            ModuleDisableOutcome outcome = service.requestEnable(core, 1);
            assertFalse(outcome.accepted(), state.name());
            assertEquals("RTS-MOD-010", outcome.code());
            assertEquals("rts.core.module.coreUndeletable", outcome.messageKey());
            assertEquals(state, outcome.state());
            assertFalse(outcome.restartRequired());
            assertTrue(outcome.dataRetained());
            assertTrue(control.configWrites().isEmpty(), state.name());
            assertNull(control.enabledValue(core));
            assertTrue(control.calls().isEmpty());
            assertEquals(1, sink.count("RTS-MOD-010"));
            assertEquals(state.name(), sink.events().get(0).fields().get("state"));
            assertFalse(service.view().restartRequired().contains(core));
        }
    }

    @Test
    void repeatedQuarantinedFailureAtSameTickAndDisabledRequestDoNotBumpRevisionWithoutContentChange() {
        ModuleId core = new ModuleId("core");
        ModuleId alpha = new ModuleId("alpha");
        ModuleId beta = new ModuleId("beta");
        FakeModuleHealthControl control = new FakeModuleHealthControl()
                .put(core, ModuleState.ENABLED).put(alpha, ModuleState.ENABLED).put(beta, ModuleState.DISABLED);
        FakeSink sink = new FakeSink();
        ModuleManagementService service = new ModuleManagementService(control, HealthPolicy.standard(), sink,
                Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC), new FakePendingWorkProbe(),
                new FakeQuiescer(), new FakeDataInventory());
        service.reportRuntimeFailure(alpha, "RTS-MOD-007", 1);
        assertEquals(ModuleHealthLevel.DEGRADED, service.view().health().stream()
                .filter(h -> h.id().equals(alpha)).findFirst().orElseThrow().level());
        service.reportRuntimeFailure(alpha, "RTS-MOD-007", 2);
        assertEquals(ModuleHealthLevel.DEGRADED, service.view().health().stream()
                .filter(h -> h.id().equals(alpha)).findFirst().orElseThrow().level());
        service.reportRuntimeFailure(alpha, "RTS-MOD-007", 3);
        assertEquals(ModuleHealthLevel.FAILED, service.view().health().stream()
                .filter(h -> h.id().equals(alpha)).findFirst().orElseThrow().level());
        assertEquals(1, sink.count("RTS-MOD-007"));
        long quarantinedRevision = service.view().revision();
        int eventsAfterQuarantine = sink.events().size();
        ModuleManagementView beforeRepeat = service.view();
        service.reportRuntimeFailure(alpha, "RTS-MOD-007", 3);
        ModuleManagementView afterRepeat = service.view();
        assertEquals(quarantinedRevision, afterRepeat.revision());
        assertEquals(beforeRepeat.health(), afterRepeat.health());
        assertEquals(beforeRepeat.observedAtTick(), afterRepeat.observedAtTick());
        assertEquals(eventsAfterQuarantine, sink.events().size());

        ModuleDisableOutcome firstDisabled = service.requestDisable(beta, 4);
        assertTrue(firstDisabled.accepted());
        assertEquals(ModuleState.DISABLED, firstDisabled.state());
        long settledRevision = service.view().revision();
        ModuleManagementView beforeIdempotent = service.view();
        ModuleDisableOutcome secondDisabled = service.requestDisable(beta, 4);
        assertTrue(secondDisabled.accepted());
        assertNull(secondDisabled.code());
        assertEquals(settledRevision, service.view().revision());
        assertEquals(beforeIdempotent.health(), service.view().health());
        assertEquals(beforeIdempotent.restartRequired(), service.view().restartRequired());
        assertEquals(beforeIdempotent.observedAtTick(), service.view().observedAtTick());
    }
}
