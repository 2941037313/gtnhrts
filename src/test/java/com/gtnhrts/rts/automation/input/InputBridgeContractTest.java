package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.core.control.ControlStateMachine;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

final class InputBridgeContractTest {

    @Test
    void nonSyntheticInputAndUnsupportedKindsNeverReachSinks() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5);
        assertTrue(f.bridge.send(f.key(5, 10), f.control));
        assertEquals(List.of("+10"), f.keys);
        InputEvent real = new InputEvent(5, InputKind.KEY, InputOwner.WORLD, 11, 0, 0, 0, false);
        assertFalse(f.bridge.send(real, f.control));
        assertEquals(InputBridgeDiagnostics.REPLAY_FORBIDDEN, f.lastError().code());
        assertEquals(List.of("+10", "-10"), f.keys);
        assertEquals("non-synthetic", f.lastError().reason());
        assertTrue(f.bridge.registry().isEmpty());

        InputBridgeFixture chars = InputBridgeFixture.acquired();
        chars.world(5);
        for (InputKind kind : List.of(InputKind.CHAR, InputKind.TEXT, InputKind.SCROLL)) {
            InputEvent event = new InputEvent(5, kind, InputOwner.WORLD, 65, 0, 0, 0, true);
            assertFalse(chars.bridge.send(event, chars.control));
            assertEquals(InputBridgeDiagnostics.UNSUPPORTED, chars.lastError().code());
        }
        assertFalse(chars.bridge.send(chars.key(5, 99), chars.control)); // forbidden key
        assertEquals(InputBridgeDiagnostics.UNSUPPORTED, chars.lastError().code());
        assertFalse(chars.bridge.send(chars.key(5, 0), chars.control)); // invalid zero key
        assertEquals(InputBridgeDiagnostics.UNSUPPORTED, chars.lastError().code());
        assertFalse(chars.bridge.send(chars.key(5, Integer.MIN_VALUE), chars.control));
        assertTrue(chars.keys.isEmpty());
        assertTrue(chars.buttons.isEmpty());
        assertTrue(chars.looks.isEmpty());

        InputBridgeFixture badButton = InputBridgeFixture.acquired();
        badButton.world(5);
        InputEvent button2 = new InputEvent(5, InputKind.MOUSE_BUTTON, InputOwner.WORLD, 1, 2, 0, 0, true);
        assertFalse(badButton.bridge.send(button2, badButton.control));
        assertEquals(InputBridgeDiagnostics.UNSUPPORTED, badButton.lastError().code());
        assertTrue(badButton.buttons.isEmpty());

        InputBridgeFixture untracked = InputBridgeFixture.acquired();
        untracked.world(5);
        assertFalse(untracked.bridge.send(untracked.key(5, -10), untracked.control));
        assertEquals(InputBridgeDiagnostics.REPLAY_FORBIDDEN, untracked.lastError().code());
        assertEquals("untracked-release", untracked.lastError().reason());
        assertTrue(untracked.keys.isEmpty());

        InputBridgeFixture wrongEventOwner = InputBridgeFixture.acquired();
        wrongEventOwner.world(5);
        InputEvent pageOwned = new InputEvent(5, InputKind.KEY, InputOwner.PAGE, 10, 0, 0, 0, true);
        assertFalse(wrongEventOwner.bridge.send(pageOwned, wrongEventOwner.control));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, wrongEventOwner.lastError().code());
        assertEquals("event-owner", wrongEventOwner.lastError().reason());
        assertTrue(wrongEventOwner.keys.isEmpty());
    }

    @Test
    void nonMainThreadPausedAndStoppedLateCallsAreRejectedWithoutSinkCalls() {
        InputBridgeFixture offThread = InputBridgeFixture.acquired();
        offThread.world(5);
        offThread.mainThread.set(false);
        assertFalse(offThread.bridge.send(offThread.key(5, 10), offThread.control));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, offThread.lastError().code());
        assertEquals("non-main-thread", offThread.lastError().reason());
        assertTrue(offThread.keys.isEmpty());
        offThread.mainThread.set(true);

        InputBridgeFixture paused = InputBridgeFixture.acquired();
        paused.world(5);
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2);
        assertFalse(paused.bridge.send(paused.key(5, 10), paused.control));
        assertEquals(InputBridgeDiagnostics.YIELDED, paused.lastError().code());
        assertTrue(paused.keys.isEmpty());

        InputBridgeFixture stopped = InputBridgeFixture.acquired();
        stopped.world(5);
        stopped.control.requestEmergencyStop(2);
        assertFalse(stopped.bridge.send(stopped.key(5, 10), stopped.control));
        assertEquals(InputBridgeDiagnostics.CANCELLED, stopped.lastError().code());
        assertTrue(stopped.keys.isEmpty());
        assertEquals(ControlOwner.STOPPED, stopped.control.owner());

        InputBridgeFixture lateAfterHeld = InputBridgeFixture.acquired();
        lateAfterHeld.world(5);
        assertTrue(lateAfterHeld.bridge.send(lateAfterHeld.key(5, 10), lateAfterHeld.control));
        lateAfterHeld.control.requestEmergencyStop(5);
        assertFalse(lateAfterHeld.bridge.send(lateAfterHeld.key(6, 11), lateAfterHeld.control));
        assertEquals(InputBridgeDiagnostics.CANCELLED, lateAfterHeld.lastError().code());
        assertEquals(List.of("+10", "-10"), lateAfterHeld.keys);
        assertTrue(lateAfterHeld.bridge.registry().isEmpty());
        assertEquals(ControlOwner.STOPPED, lateAfterHeld.control.owner());
    }

    @Test
    void diagnosticsAreDeidentifiedAndDeduplicatedPerTickCode() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        f.world(5);
        f.mainThread.set(false);
        assertFalse(f.bridge.send(f.key(5, 10), f.control));
        assertFalse(f.bridge.send(f.key(5, 11), f.control));
        assertEquals(1, f.diagnostics.errors().size(), "same tick+code must not spam");
        InputBridgeDiagnostics.Entry entry = f.lastError();
        assertEquals(5L, entry.tick());
        assertEquals(InputKind.KEY, entry.kind());
        assertEquals(InputOwner.WORLD, entry.owner());
        assertNull(entry.leaseId());
        assertEquals("non-main-thread", entry.reason());
        assertFalse(entry.toString().contains("keyCode"));
        assertFalse(entry.toString().contains("+10"));

        f.mainThread.set(true);
        f.world(7);
        assertTrue(f.bridge.send(f.key(7, 10), f.control));
        f.world(8);
        f.bridge.send(f.look(8, 12.5, -4.5), f.control);
        assertFalse(f.bridge.send(new InputEvent(8, InputKind.CHAR, InputOwner.WORLD, 65, 0, 0, 0, true),
                f.control));
        InputBridgeDiagnostics.Entry charError = f.lastError();
        assertEquals(InputBridgeDiagnostics.UNSUPPORTED, charError.code());
        assertEquals("unsupported-kind", charError.reason());
        assertEquals("rts.automation.input.unsupported", charError.messageKey());
        assertFalse(charError.toString().contains("65"));
        assertTrue(f.bridge.diagnostics().snapshot().stream().allMatch(e -> e.reason().matches("[a-z0-9_-]+")));
    }
}

/** Shared deterministic harness: real P019 state machine + neutral fake world/sinks/main flag. */
final class InputBridgeFixture implements WorldQuery {
    static final TaskId TASK = TaskId.parse("00000000-0000-0000-0000-000000000044");
    final AtomicBoolean mainThread = new AtomicBoolean(true);
    final InputBridgeConfig config;
    final ControlStateMachine control = new ControlStateMachine(7L);
    final AtomicReference<InputRouteView> route = new AtomicReference<>(InputRouteView.unavailable());
    final InputOwnerSource ownerSource = route::get;
    final InputBridgeDiagnostics diagnostics = new InputBridgeDiagnostics();
    final List<String> keys = new ArrayList<>();
    final List<String> buttons = new ArrayList<>();
    final List<String> looks = new ArrayList<>();
    final InputBridge bridge;
    long revision = 7L;
    ControlLease lease;

    InputBridgeFixture() {
        this.config = InputBridgeConfig.standard(Set.of(10, 11, 12), mainThread::get);
        this.bridge = InputBridge.create(config, this, ownerSource,
                (key, down) -> keys.add((down ? "+" : "-") + key),
                (button, down) -> buttons.add((down ? "+m" : "-m") + button),
                (yaw, pitch) -> looks.add(yaw + "," + pitch), diagnostics);
    }

    InputBridgeFixture(InputBridgeConfig config) {
        this.config = config;
        this.bridge = InputBridge.create(config, this, ownerSource,
                (key, down) -> keys.add((down ? "+" : "-") + key),
                (button, down) -> buttons.add((down ? "+m" : "-m") + button),
                (yaw, pitch) -> looks.add(yaw + "," + pitch), diagnostics);
    }

    static InputBridgeFixture acquired() {
        InputBridgeFixture fixture = new InputBridgeFixture();
        fixture.lease = fixture.control.acquireAuto(TASK, 1L);
        assertNotNull(fixture.lease, "fixture must acquire P019 lease");
        return fixture;
    }

    void world(long tick) {
        route.set(InputRouteView.of(InputOwner.WORLD, 1L, tick));
    }

    void owner(InputOwner owner, long tick) {
        route.set(InputRouteView.of(owner, 1L, tick));
    }

    InputEvent key(long tick, int signedCode) {
        return synthetic(tick, InputKind.KEY, signedCode, 0, 0, 0);
    }

    InputEvent mouse(long tick, int button, int actionSign) {
        return synthetic(tick, InputKind.MOUSE_BUTTON, actionSign, button, 0, 0);
    }

    InputEvent look(long tick, double yaw, double pitch) {
        return synthetic(tick, InputKind.MOUSE_MOVE, 0, 0, yaw, pitch);
    }

    InputEvent synthetic(long tick, InputKind kind, int keyCode, int mouseButton, double yaw, double pitch) {
        return new InputEvent(tick, kind, InputOwner.WORLD, keyCode, mouseButton, yaw, pitch, true);
    }

    InputEvent physical(long tick, InputKind kind, int keyCode, int mouseButton) {
        return new InputEvent(tick, kind, InputOwner.WORLD, keyCode, mouseButton, 0, 0, false);
    }

    InputBridgeDiagnostics.Entry lastError() {
        List<InputBridgeDiagnostics.Entry> errors = diagnostics.errors();
        assertFalse(errors.isEmpty(), "expected a diagnostic");
        return errors.get(errors.size() - 1);
    }

    InputBridgeService newService(Predicate<InputEvent> automatedWindowEsc) {
        return new InputBridgeService(config, this, control,
                (key, down) -> keys.add((down ? "+" : "-") + key),
                (button, down) -> buttons.add((down ? "+m" : "-m") + button),
                (yaw, pitch) -> looks.add(yaw + "," + pitch), automatedWindowEsc);
    }

    @Override
    public long revision() {
        return revision;
    }

    @Override
    public WorldSnapshot snapshot(ViewScope scope) {
        throw new UnsupportedOperationException("input bridge guard reads revision only");
    }
}
