package com.gtnhrts.rts.test.core.module.health;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.core.module.health.*;
import com.gtnhrts.rts.test.core.module.health.testkit.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ModuleDisablePendingTest {
    private static final ModuleId CORE = new ModuleId("core");
    private static final ModuleId ALPHA = new ModuleId("alpha");
    private static final TaskId TASK = TaskId.of(UUID.fromString("00000000-0000-0000-0000-000000000028"));

    private static ModuleHealthDiagnostics diagnostics(FakeSink sink) {
        return new ModuleHealthDiagnostics(sink, Clock.fixed(Instant.parse("2026-12-23T15:20:00Z"), ZoneOffset.UTC),
                HealthPolicy.standard());
    }

    @Test
    void pendingWorkIsQuiescedThenUnconfirmedTaskAllowsDisableWithOneDiagnosis() {
        FakeModuleHealthControl control = new FakeModuleHealthControl().put(CORE, ModuleState.ENABLED).put(ALPHA, ModuleState.ENABLED);
        FakePendingWorkProbe probe = new FakePendingWorkProbe().set(ALPHA,
                new PendingWork(2, 1, 1, 1, 1, 1, 1));
        FakeQuiescer quiescer = new FakeQuiescer().result(ALPHA, new PendingWork(2, 0, 0, 0, 0, 0, 0), List.of(TASK));
        FakeSink sink = new FakeSink();
        ModuleDisableCoordinator coordinator = new ModuleDisableCoordinator(control, probe, quiescer, diagnostics(sink));
        ModuleDisableOutcome outcome = coordinator.requestDisable(ALPHA, 5);
        assertTrue(outcome.accepted());
        assertEquals(ModuleState.DISABLED, outcome.state());
        assertEquals("RTS-MOD-009", outcome.code());
        assertEquals("rts.core.module.disabledWithAttention", outcome.messageKey());
        assertEquals(List.of(TASK), outcome.attentionTasks());
        assertTrue(outcome.dataRetained());
        assertFalse(outcome.restartRequired());
        assertEquals(5, outcome.observedAtTick());
        assertEquals(List.of("alpha@5"), quiescer.calls());
        assertEquals(List.of("disable:alpha:USER"), control.calls());
        assertEquals(1, sink.count("RTS-MOD-009"));
        assertEquals("1", sink.events().get(0).fields().get("attentionCount"));
        assertTrue(outcome.attentionTasks().stream().allMatch(t -> t.equals(TASK)));
        ModuleDisableOutcome again = coordinator.requestDisable(ALPHA, 6);
        assertTrue(again.accepted());
        assertNull(again.code());
        assertTrue(again.attentionTasks().isEmpty());
        assertEquals(1, probe.calls());
        assertEquals(1, sink.count("RTS-MOD-009"));
        assertEquals(ModuleDisableOutcome.class.getRecordComponents().length, 9);
    }

    @Test
    void probeOrQuiesceFailureAndRemainingInFlightFailClosedWithoutDisable() {
        FakeModuleHealthControl control = new FakeModuleHealthControl().put(ALPHA, ModuleState.ENABLED);
        FakeSink sink = new FakeSink();
        ModuleHealthDiagnostics diag = diagnostics(sink);
        FakePendingWorkProbe probe = new FakePendingWorkProbe().failWith(new IllegalStateException("probe timeout"));
        FakeQuiescer quiescer = new FakeQuiescer();
        ModuleDisableOutcome failedProbe = new ModuleDisableCoordinator(control, probe, quiescer, diag).requestDisable(ALPHA, 1);
        assertFalse(failedProbe.accepted());
        assertEquals("RTS-MOD-009", failedProbe.code());
        assertEquals(ModuleState.ENABLED, failedProbe.state());
        assertTrue(failedProbe.dataRetained());
        assertTrue(control.calls().isEmpty());
        assertTrue(quiescer.calls().isEmpty());
        assertEquals(1, sink.count("RTS-MOD-009"));

        FakePendingWorkProbe pendingProbe = new FakePendingWorkProbe().set(ALPHA, new PendingWork(1, 1, 0, 0, 1, 0, 0));
        FakeQuiescer failing = new FakeQuiescer().failWith(new IllegalStateException("cannot yield"));
        ModuleDisableOutcome failedQuiesce = new ModuleDisableCoordinator(control, pendingProbe, failing, diag).requestDisable(ALPHA, 2);
        assertFalse(failedQuiesce.accepted());
        assertEquals("RTS-MOD-009", failedQuiesce.code());
        assertEquals(ModuleState.ENABLED, failedQuiesce.state());
        assertTrue(control.calls().isEmpty());

        FakeQuiescer remaining = new FakeQuiescer().result(ALPHA, new PendingWork(0, 1, 1, 0, 1, 0, 0), List.of(TASK));
        FakeSink sink2 = new FakeSink();
        ModuleDisableOutcome stillBusy = new ModuleDisableCoordinator(control, new FakePendingWorkProbe().set(ALPHA,
                new PendingWork(1, 1, 1, 0, 1, 0, 0)), remaining, diagnostics(sink2)).requestDisable(ALPHA, 3);
        assertFalse(stillBusy.accepted());
        assertEquals("RTS-MOD-009", stillBusy.code());
        assertEquals(ModuleState.ENABLED, stillBusy.state());
        assertEquals(List.of(TASK), stillBusy.attentionTasks());
        assertTrue(control.calls().isEmpty());
        assertEquals(ModuleState.ENABLED, control.statuses().get(0).state());
        assertEquals(1, sink2.count("RTS-MOD-009"));
    }

    @Test
    void coreIsNeverDisabledAndIdleModuleDisablesWithoutAttention() {
        FakeModuleHealthControl control = new FakeModuleHealthControl().put(CORE, ModuleState.ENABLED)
                .put(ALPHA, ModuleState.ENABLED).put(new ModuleId("beta"), ModuleState.ENABLED);
        FakePendingWorkProbe probe = new FakePendingWorkProbe();
        FakeQuiescer quiescer = new FakeQuiescer();
        FakeSink sink = new FakeSink();
        ModuleDisableCoordinator coordinator = new ModuleDisableCoordinator(control, probe, quiescer, diagnostics(sink));
        ModuleDisableOutcome core = coordinator.requestDisable(CORE, 1);
        assertFalse(core.accepted());
        assertEquals("RTS-MOD-010", core.code());
        assertEquals(ModuleState.ENABLED, core.state());
        assertTrue(core.dataRetained());
        assertEquals(0, probe.calls());
        assertTrue(control.calls().isEmpty());
        assertEquals(1, sink.count("RTS-MOD-010"));
        ModuleDisableOutcome idle = coordinator.requestDisable(ALPHA, 2);
        assertTrue(idle.accepted());
        assertEquals(ModuleState.DISABLED, idle.state());
        assertNull(idle.code());
        assertTrue(idle.attentionTasks().isEmpty());
        assertEquals(1, probe.calls());
        assertTrue(quiescer.calls().isEmpty());
        assertEquals(List.of("disable:alpha:USER"), control.calls());
        assertEquals(0, sink.count("RTS-MOD-009"));
    }

    @Test
    void remainingNonTerminalTasksWithoutAttentionFailClosedAsPendingUnconfirmed() {
        FakeModuleHealthControl control = new FakeModuleHealthControl().put(ALPHA, ModuleState.ENABLED);
        FakePendingWorkProbe probe = new FakePendingWorkProbe().set(ALPHA, new PendingWork(1, 1, 1, 0, 1, 0, 0));
        FakeQuiescer inconsistent = new FakeQuiescer().result(ALPHA, new PendingWork(2, 0, 0, 0, 0, 0, 0), List.of());
        FakeSink sink = new FakeSink();
        ModuleDisableCoordinator coordinator = new ModuleDisableCoordinator(control, probe, inconsistent, diagnostics(sink));
        ModuleDisableOutcome outcome = coordinator.requestDisable(ALPHA, 7);
        assertFalse(outcome.accepted());
        assertEquals("RTS-MOD-009", outcome.code());
        assertEquals("rts.core.module.pendingUnconfirmed", outcome.messageKey());
        assertEquals(ModuleState.ENABLED, outcome.state());
        assertTrue(outcome.attentionTasks().isEmpty());
        assertTrue(outcome.dataRetained());
        assertFalse(outcome.restartRequired());
        assertTrue(control.calls().isEmpty());
        assertEquals(ModuleState.ENABLED, control.statuses().get(0).state());
        assertEquals(List.of("alpha@7"), inconsistent.calls());
        assertEquals(1, sink.count("RTS-MOD-009"));
        assertEquals("0", sink.events().get(0).fields().get("attentionCount"));
    }
}
