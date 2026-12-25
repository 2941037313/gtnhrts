package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.List;
import org.junit.jupiter.api.Test;

final class InputOwnershipGuardTest {

    @Test
    void missingStaleNonWorldAndThrowingOwnerSourceFailClosed() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        GuardVerdict unavailable = f.bridge.guard().check(2L, f.control);
        assertFalse(unavailable.allowed());
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, unavailable.code());
        assertEquals("owner-missing", f.lastError().reason());

        f.owner(InputOwner.IME_COMPOSING, 3L);
        GuardVerdict ime = f.bridge.guard().check(3L, f.control);
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, ime.code());
        assertEquals("owner-not-world", f.lastError().reason());
        assertEquals(InputOwner.IME_COMPOSING, f.lastError().owner());

        f.owner(InputOwner.AUTOMATION_GUARD, 4L);
        GuardVerdict guardOwner = f.bridge.guard().check(4L, f.control);
        assertEquals("owner-not-world", f.lastError().reason());
        assertEquals(InputOwner.AUTOMATION_GUARD, f.lastError().owner());

        f.owner(InputOwner.WORLD, 5L);
        GuardVerdict tooOld = f.bridge.guard().check(8L, f.control); // maxOwnerAgeTicks=2
        assertFalse(tooOld.allowed());
        assertEquals("owner-stale", f.lastError().reason());
        f.owner(InputOwner.WORLD, 8L);
        GuardVerdict future = f.bridge.guard().check(6L, f.control);
        assertFalse(future.allowed());
        assertEquals("owner-stale", f.lastError().reason());
        f.owner(InputOwner.WORLD, 6L);
        assertTrue(f.bridge.guard().check(6L, f.control).allowed());

        InputBridgeDiagnostics diagnostics = new InputBridgeDiagnostics();
        InputGuard nullSource = new InputGuard(f.config, f, () -> null, diagnostics);
        assertFalse(nullSource.check(7L, f.control).allowed());
        assertEquals("owner-missing", diagnostics.errors().get(diagnostics.errors().size() - 1).reason());
        InputGuard throwingSource = new InputGuard(f.config, f, () -> {
            throw new IllegalStateException("P107 route absent");
        }, diagnostics);
        assertFalse(throwingSource.check(8L, f.control).allowed());
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT,
                diagnostics.errors().get(diagnostics.errors().size() - 1).code());
    }

    @Test
    void leaseMissingWorldRevisionChangeAndReacquireAreCheckedEveryCall() {
        InputBridgeFixture noLease = new InputBridgeFixture();
        noLease.world(2L);
        GuardVerdict missing = noLease.bridge.guard().check(2L, noLease.control);
        assertFalse(missing.allowed());
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, noLease.lastError().code());
        assertEquals("lease-missing", noLease.lastError().reason());
        assertTrue(noLease.keys.isEmpty());

        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5L);
        assertTrue(f.bridge.guard().check(5L, f.control).allowed());
        assertEquals(7L, f.lease.worldRevision());
        f.revision = 8L;
        GuardVerdict changed = f.bridge.guard().check(5L, f.control);
        assertFalse(changed.allowed());
        assertEquals("revision-changed", f.lastError().reason());
        assertEquals(f.lease.leaseId(), f.lastError().leaseId());
        assertEquals(7L, f.lastError().revision());
        assertFalse(f.bridge.send(f.key(5, 10), f.control));
        assertTrue(f.keys.isEmpty(), "revision mismatch must not call any sender");

        assertTrue(f.control.onWorldRevision(8L, 6L));
        f.world(6L);
        assertFalse(f.bridge.guard().check(6L, f.control).allowed());
        assertEquals("lease-missing", f.lastError().reason());

        ControlLease renewed = f.control.acquireAuto(InputBridgeFixture.TASK, 7L);
        assertEquals(8L, renewed.worldRevision());
        f.world(8L);
        assertTrue(f.bridge.guard().check(8L, f.control).allowed());
        assertTrue(f.bridge.send(f.key(8, 10), f.control));
        assertEquals(ControlOwner.AUTO, f.control.owner());
        assertEquals(InputOwner.WORLD, InputOwnerSource.world().currentOwner());
    }

    @Test
    void pausedPlayerWaitingAndStoppedMapToYieldedOrCancelledAndNeverAutoResume() {
        assertNonAuto(ControlOwner.PAUSED, InputBridgeDiagnostics.YIELDED, fixture -> {
            fixture.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        });
        assertNonAuto(ControlOwner.PLAYER, InputBridgeDiagnostics.YIELDED, fixture -> {
            fixture.control.requestPlayerOwnership(PlayerControl.Reason.MANUAL_INPUT, 2L);
        });
        assertNonAuto(ControlOwner.WAITING_PLAYER, InputBridgeDiagnostics.YIELDED, fixture -> {
            fixture.control.requestPlayerOwnership(PlayerControl.Reason.GUI_OPEN, 2L);
        });
        InputBridgeFixture stopped = InputBridgeFixture.acquired();
        stopped.world(5L);
        stopped.control.requestEmergencyStop(2L);
        GuardVerdict verdict = stopped.bridge.guard().check(5L, stopped.control);
        assertFalse(verdict.allowed());
        assertEquals(InputBridgeDiagnostics.CANCELLED, verdict.code());
        assertEquals("stopped-or-cancelled", stopped.lastError().reason());
        assertFalse(stopped.bridge.guard().check(5L, stopped.control).allowed());
        assertEquals(ControlOwner.STOPPED, stopped.control.owner());
        assertNull(stopped.control.state().lease());
        assertTrue(stopped.keys.isEmpty());

        InputGuard nullControl = new InputGuard(stopped.config, stopped, stopped.ownerSource, stopped.diagnostics);
        GuardVerdict nullVerdict = nullControl.check(5L, null);
        assertFalse(nullVerdict.allowed());
        assertEquals("control-null", stopped.lastError().reason());
    }

    @Test
    void guardFailuresReleaseHeldInputAndWithholdTheSameOldLease() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5L);
        assertTrue(f.bridge.send(f.key(5, 10), f.control));
        assertTrue(f.bridge.send(f.key(5, 11), f.control));
        assertTrue(f.bridge.send(f.mouse(5, 0, 1), f.control));
        assertEquals(List.of("+10", "+11"), f.keys);
        assertEquals(List.of("+m0"), f.buttons);

        f.owner(InputOwner.PAGE, 6L);
        GuardVerdict denied = f.bridge.onTick(6L, f.control);
        assertFalse(denied.allowed());
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, denied.code());
        assertEquals(List.of("+10", "+11", "-10", "-11"), f.keys);
        assertEquals(List.of("+m0", "-m0"), f.buttons);
        assertTrue(f.bridge.registry().isEmpty());
        assertEquals(f.lease.leaseId(), f.bridge.withheldLeaseId());

        f.world(7L);
        assertFalse(f.bridge.send(f.key(7, 12), f.control));
        assertEquals("recheck-required", f.lastError().reason());
        assertFalse(f.keys.contains("+12"));
        InputGuard fresh = f.bridge.guard();
        assertTrue(fresh.check(7L, f.control).allowed(), "raw guard is allow; bridge latch enforces recheck");
        assertFalse(f.bridge.onTick(7L, f.control).allowed());
        assertEquals("recheck-required", f.lastError().reason());
    }

    private static void assertNonAuto(ControlOwner expectedOwner, String expectedCode,
            java.util.function.Consumer<InputBridgeFixture> transition) {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(2L);
        transition.accept(f);
        assertEquals(expectedOwner, f.control.owner());
        GuardVerdict verdict = f.bridge.guard().check(2L, f.control);
        assertFalse(verdict.allowed());
        assertEquals(expectedCode, verdict.code());
        assertEquals(expectedOwner, f.control.owner());
        assertFalse(f.bridge.guard().check(3L, f.control).allowed());
        assertEquals(expectedOwner, f.control.owner(), "guard must never call requestResume/requestAutoAfterPlayer");
    }
}
