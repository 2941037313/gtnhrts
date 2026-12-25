package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class SyntheticInputReleaseTest {

    @Test
    void releaseAllClearsEveryPressedKeyAndButtonOnceAndCompletesNormalReleaseWithoutLatch() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(2L);
        assertTrue(f.bridge.send(f.key(2, 10), f.control));
        assertTrue(f.bridge.send(f.key(2, 11), f.control));
        assertTrue(f.bridge.send(f.mouse(2, 0, 1), f.control));
        assertTrue(f.bridge.send(f.mouse(2, 1, 1), f.control));
        assertEquals(Set.of(10, 11), f.bridge.pressedKeys());
        assertEquals(Set.of(0, 1), f.bridge.pressedButtons());
        assertEquals(4, f.bridge.eventsThisTick());

        f.bridge.releaseAll("path-complete");
        assertEquals(List.of("+10", "+11", "-10", "-11"), f.keys);
        assertEquals(List.of("+m0", "+m1", "-m0", "-m1"), f.buttons);
        assertTrue(f.bridge.registry().isEmpty());
        assertEquals("path-complete", f.bridge.lastReleaseReason());
        int releases = (int) f.diagnostics.snapshot().stream().filter(e -> e.code() == null).count();
        assertEquals(1, releases);
        assertEquals("rts.automation.input.released",
                f.diagnostics.snapshot().stream().filter(e -> e.code() == null).findFirst().orElseThrow().messageKey());

        f.bridge.releaseAll("again");
        f.bridge.releaseAll("third");
        assertEquals(4 + 4, f.keys.size() + f.buttons.size(), "repeated release never re-sends key up");
        assertEquals("third", f.bridge.lastReleaseReason());
        assertEquals(releases, (int) f.diagnostics.snapshot().stream().filter(e -> e.code() == null).count());
        assertTrue(f.bridge.withheldLeaseId() == null, "normal completion release does not poison the lease");

        f.world(3L);
        assertTrue(f.bridge.send(f.key(3, 12), f.control), "same healthy lease can start a new action after completion");
        assertEquals("+12", f.keys.get(f.keys.size() - 1));
    }

    @Test
    void duplicatePressesAreIdempotentAndEventBudgetDropsWithoutSecondAction() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(2L);
        assertTrue(f.bridge.send(f.key(2, 10), f.control));
        assertTrue(f.bridge.send(f.key(2, 10), f.control));
        assertEquals(List.of("+10"), f.keys);
        assertEquals(1, f.bridge.eventsThisTick());
        assertTrue(f.bridge.send(f.mouse(2, 0, 1), f.control));
        assertTrue(f.bridge.send(f.mouse(2, 0, 1), f.control));
        assertEquals(List.of("+m0"), f.buttons);
        assertEquals(2, f.bridge.eventsThisTick());
        assertTrue(f.bridge.send(f.look(2, 90.0, -90.0), f.control));
        assertEquals(List.of("30.0,-20.0"), f.looks, "look increments are clamped to configured degrees");
        assertEquals(3, f.bridge.eventsThisTick());

        InputBridgeConfig strict = InputBridgeConfig.standard(Set.of(10, 11, 12), () -> true)
                .withMaxEventsPerTick(2);
        InputBridgeFixture limited = new InputBridgeFixture(strict);
        limited.lease = limited.control.acquireAuto(InputBridgeFixture.TASK, 1L);
        assertNotNull(limited.lease);
        limited.world(2L);
        assertTrue(limited.bridge.send(limited.key(2, 10), limited.control));
        assertTrue(limited.bridge.send(limited.key(2, 11), limited.control));
        assertFalse(limited.bridge.send(limited.mouse(2, 0, 1), limited.control));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, limited.lastError().code());
        assertEquals("event-limit", limited.lastError().reason());
        assertEquals(List.of("+10", "+11", "-10", "-11"), limited.keys);
        assertTrue(limited.buttons.isEmpty(), "over-limit mouse press must never reach the sink");
        assertTrue(limited.bridge.registry().isEmpty(), "over-limit releases all already-held synthetic inputs");
        assertEquals(2, limited.bridge.eventsThisTick());
    }

    @Test
    void pauseEmergencyStopAndManualReleasesLeaveNoStuckKeysOrMouseButtons() {
        InputBridgeFixture paused = InputBridgeFixture.acquired();
        paused.world(2L);
        assertTrue(paused.bridge.send(paused.key(2, 10), paused.control));
        assertTrue(paused.bridge.send(paused.mouse(2, 0, 1), paused.control));
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 3L);
        GuardVerdict pauseVerdict = paused.bridge.onTick(3L, paused.control);
        assertFalse(pauseVerdict.allowed());
        assertEquals(InputBridgeDiagnostics.YIELDED, pauseVerdict.code());
        assertEquals(List.of("+10", "-10"), paused.keys);
        assertEquals(List.of("+m0", "-m0"), paused.buttons);
        assertTrue(paused.bridge.registry().isEmpty());
        assertFalse(paused.bridge.onTick(3L, paused.control).allowed());
        int keyLogSize = paused.keys.size();
        int buttonLogSize = paused.buttons.size();
        paused.bridge.releaseAll("repeat");
        assertEquals(keyLogSize, paused.keys.size());
        assertEquals(buttonLogSize, paused.buttons.size());
        assertEquals(1, paused.diagnostics.errors().stream().filter(e -> e.code().equals(
                InputBridgeDiagnostics.YIELDED)).count(), "same tick/code diagnostic is not duplicated");

        InputBridgeFixture stopped = InputBridgeFixture.acquired();
        stopped.world(2L);
        assertTrue(stopped.bridge.send(stopped.key(2, 12), stopped.control));
        assertTrue(stopped.bridge.send(stopped.mouse(2, 1, 1), stopped.control));
        stopped.control.requestEmergencyStop(3L);
        GuardVerdict stopVerdict = stopped.bridge.onTick(3L, stopped.control);
        assertFalse(stopVerdict.allowed());
        assertEquals(InputBridgeDiagnostics.CANCELLED, stopVerdict.code());
        assertEquals(List.of("+12", "-12"), stopped.keys);
        assertEquals(List.of("+m1", "-m1"), stopped.buttons);
        assertTrue(stopped.bridge.registry().isEmpty());
        assertEquals(com.gtnhrts.rts.api.nav.ControlOwner.STOPPED, stopped.control.owner());

        InputBridgeFixture untracked = InputBridgeFixture.acquired();
        untracked.world(2L);
        assertFalse(untracked.bridge.send(untracked.key(2, -10), untracked.control));
        assertEquals(InputBridgeDiagnostics.REPLAY_FORBIDDEN, untracked.lastError().code());
        assertEquals("untracked-release", untracked.lastError().reason());
        assertTrue(untracked.bridge.registry().isEmpty());
        assertTrue(untracked.keys.isEmpty());
        untracked.bridge.releaseAll("idle");
        untracked.bridge.releaseAll("idle2");
        assertEquals("idle2", untracked.bridge.lastReleaseReason());
        assertTrue(untracked.diagnostics.snapshot().stream().noneMatch(e -> e.code() == null),
                "idle releaseAll emits no fake released action");
    }
}
