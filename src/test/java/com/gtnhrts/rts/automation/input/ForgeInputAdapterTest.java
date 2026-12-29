package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Neutral adapter/policy contract for the Forge host: RTS bindings, menu/chat keys and raw modifier
 * keys never become manual world input (so P/Shift+P keep their UiModule semantics); movement and
 * mouse buttons do; PLAYER/WAITING_PLAYER only resume through an explicit re-arm + P019 recheck.
 */
final class ForgeInputAdapterTest {

    @Test
    void rtsMenuAndModifierKeysAreNeverForwardedAsManualInput() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);

        int[] ignored = {
                InputWiringHarness.KEY_COMMANDER, // B: UiModule opens the Commander window
                InputWiringHarness.KEY_BUILD, // G: UiModule opens build page
                InputWiringHarness.KEY_PAUSE, // P / Shift+P: UiModule pause/stop semantics
                InputWiringHarness.KEY_ESCAPE,
                InputWiringHarness.KEY_INVENTORY,
                InputWiringHarness.KEY_CHAT,
                InputWiringHarness.KEY_COMMAND,
                InputWiringHarness.KEY_PLAYERLIST,
                InputWiringHarness.KEY_DROP,
                InputWiringHarness.KEY_PICK,
                InputWiringHarness.KEY_HOTBAR_1,
                61, // F3 debug
                0,
                -1,
                // Raw modifier keys (Shift/Control are the default sneak/sprint bindings).
                InputWiringHarness.KEY_SNEAK,
                InputWiringHarness.KEY_SPRINT,
                54, 157, 56, 184, 219, 220
        };
        for (int keyCode : ignored) {
            assertFalse(h.adapter.onPhysicalKey(2L, keyCode, true, false), "must not forward key " + keyCode);
            assertFalse(h.adapter.onPhysicalKey(2L, keyCode, false, false), "must not forward release " + keyCode);
        }
        assertEquals(ControlOwner.AUTO, h.control.owner(), "RTS/menu/modifier presses never take over");
        assertEquals(PlayerControl.Reason.NONE, h.control.reason());
        assertEquals(List.of(), h.keys);
        assertEquals(List.of(), h.buttons);
        assertTrue(h.diagnostics().errors().isEmpty());

        // A plain movement key still takes over.
        assertTrue(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_FORWARD, true, false));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.MANUAL_INPUT, h.control.reason());
        assertEquals(List.of(), h.keys, "observed movement is never synthesized");
    }

    @Test
    void pKeySemanticsStayWithTheExplicitUiHandler() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));

        // P and Shift+P are not forwarded as manual world input; UiModule handles them on the same
        // KeyInputEvent (P: AUTO->pause, Shift+P: emergency stop).
        assertFalse(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_PAUSE, true, false));
        assertFalse(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_SNEAK, true, false));
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(PlayerControl.Reason.NONE, h.control.reason(), "P must not become MANUAL_INPUT takeover");

        // UiModule's P branch while AUTO.
        h.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        assertEquals(ControlOwner.PAUSED, h.control.owner());
        assertEquals(PlayerControl.Reason.USER_PAUSE, h.control.reason());
        h.tick(2L);
        assertFalse(h.live.lastVerdict().allowed());
        assertEquals(InputBridgeDiagnostics.YIELDED, h.live.lastVerdict().code());
        assertEquals(List.of("+17", "-17"), h.keys, "pause releases held synthetic keys");
        assertTrue(h.live.bridge().registry().isEmpty());

        // P again while paused does nothing; Shift+P is UiModule's emergency-stop chord.
        assertFalse(h.adapter.onPhysicalKey(3L, InputWiringHarness.KEY_PAUSE, true, false));
        assertEquals(ControlOwner.PAUSED, h.control.owner());
        h.control.requestEmergencyStop(3L);
        assertEquals(ControlOwner.STOPPED, h.control.owner());
        assertEquals(PlayerControl.Reason.EMERGENCY_STOP, h.control.reason());
        h.tick(3L);
        assertFalse(h.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.CANCELLED, h.lastError().code());
        assertEquals("stopped-or-cancelled", h.lastError().reason());
        assertEquals(List.of("+17", "-17"), h.keys);
        assertEquals(ControlOwner.STOPPED, h.control.owner(), "input layer never resumes after an emergency stop");
    }

    @Test
    void playerAndWaitingPlayerNeedExplicitReArmAndNewLeaseBeforeAutomationResumes() {
        // PLAYER (manual movement takeover) keeps P019 ownership until W7's explicit re-arm path.
        InputWiringHarness player = new InputWiringHarness().acquired();
        player.tick(1L);
        assertTrue(player.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_FORWARD, true, false));
        assertEquals(ControlOwner.PLAYER, player.control.owner());
        player.tick(2L);
        assertFalse(player.pressSyntheticKey(2L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.YIELDED, player.lastError().code());
        assertEquals("player", player.lastError().reason());
        assertEquals(ControlOwner.PLAYER, player.control.owner(), "adapter never re-arms on its own");

        assertTrue(player.live.rearmAfterPlayer(3L), "explicit P-key/UI re-arm");
        assertEquals(ControlOwner.AUTO, player.control.owner());
        assertNull(player.control.state().lease(), "re-arm does not grant the old lease back");
        com.gtnhrts.rts.api.nav.ControlLease renewed = player.control.acquireAuto(InputWiringHarness.TASK, 3L);
        assertNotNull(renewed);
        player.tick(3L);
        assertTrue(player.live.lastVerdict().allowed());
        assertTrue(player.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT));
        assertEquals("+30", player.keys.get(player.keys.size() - 1));

        // WAITING_PLAYER (manual window) follows the same explicit path.
        InputWiringHarness window = new InputWiringHarness().acquired();
        window.tick(1L);
        assertTrue(window.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));
        window.autoWindowProbe.set(false);
        assertFalse(window.adapter.onWindowOpened(2L));
        assertEquals(ControlOwner.WAITING_PLAYER, window.control.owner());
        window.tick(2L);
        assertFalse(window.pressSyntheticKey(2L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.YIELDED, window.lastError().code());
        assertEquals("waiting_player", window.lastError().reason());
        assertEquals(ControlOwner.WAITING_PLAYER, window.control.owner());

        // Player closes the UI, then W7's explicit-start re-arm fires (production: rearm only once
        // the world layer is active again).
        window.adapter.onWindowClosed(3L);
        assertEquals(InputOwner.WORLD, window.live.ownerSource().currentOwner());
        assertTrue(window.live.rearmAfterPlayer(3L));
        assertEquals(ControlOwner.AUTO, window.control.owner());
        assertNotNull(window.control.acquireAuto(InputWiringHarness.TASK, 3L));
        window.tick(4L);
        assertTrue(window.live.lastVerdict().allowed());
        assertNull(window.live.bridge().withheldLeaseId());
        assertTrue(window.pressSyntheticKey(4L, InputWiringHarness.KEY_LEFT));
        assertEquals("+30", window.keys.get(window.keys.size() - 1));
    }

    @Test
    void movementForwardingIgnoresRepeatsAndIdleAutoTicksRecordNoLeaseMissingNoise() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertFalse(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_FORWARD, true, true), "repeats are ignored");
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertTrue(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_JUMP, true, false));
        assertEquals(ControlOwner.PLAYER, h.control.owner());
        assertTrue(h.adapter.onPhysicalKey(2L, InputWiringHarness.KEY_JUMP, false, false), "release is observed");
        assertEquals(2L, h.control.sinceTick(), "release never changes ownership");
        assertEquals(List.of(), h.keys);
        assertEquals(List.of(), h.buttons);
        assertTrue(h.adapter.onPhysicalKey(3L, InputWiringHarness.KEY_LEFT, true, false));
        assertEquals(ControlOwner.PLAYER, h.control.owner());

        // Idle AUTO (no task lease): ticks must not call the guard, or every idle tick would record
        // RTS-INT-014 lease-missing. A send still fail-closes, and manual input still takes over.
        InputWiringHarness idle = new InputWiringHarness();
        idle.tick(1L);
        idle.tick(2L);
        idle.tick(3L);
        assertTrue(idle.diagnostics().errors().isEmpty(), "idle AUTO ticks record no lease-missing noise");
        assertFalse(idle.pressSyntheticKey(3L, InputWiringHarness.KEY_FORWARD));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, idle.lastError().code());
        assertEquals("lease-missing", idle.lastError().reason());
        assertTrue(idle.keys.isEmpty());
        assertTrue(idle.adapter.onPhysicalKey(4L, InputWiringHarness.KEY_FORWARD, true, false));
        assertEquals(ControlOwner.PLAYER, idle.control.owner());
    }

    @Test
    void policyExcludesRtsBindingsBlockedKeysAndRawModifiers() {
        PhysicalInputPolicy policy = PhysicalInputPolicy.of(
                Set.of(17, 48, 25, 18, 42, 29, 57), Set.of(48, 25), Set.of(18));
        assertEquals(Set.of(17, 42, 29, 57), policy.syntheticKeyCodes(), "B/P/E are removed from movement codes");
        assertEquals(Set.of(17, 57), policy.physicalKeyCodes(), "Shift/Control movement binds never take over");
        assertTrue(policy.isRtsKey(48));
        assertTrue(policy.isRtsKey(25));
        assertTrue(policy.isBlockedKey(18));
        assertTrue(policy.isBlockedKey(1), "Escape is always blocked");
        assertTrue(policy.isForwardablePhysicalKey(17));
        assertTrue(policy.isForwardablePhysicalKey(57));
        for (int keyCode : new int[] {48, 25, 18, 42, 29, 34, 1, 0, -1}) {
            assertFalse(policy.isForwardablePhysicalKey(keyCode), "must not forward " + keyCode);
        }
        assertTrue(policy.isModifierKey(42));
        assertTrue(policy.isModifierKey(29));
        assertFalse(policy.isModifierKey(17));
        assertFalse(policy.mouseMotionTakeover());
        assertTrue(policy.withMouseMotionTakeover(true).mouseMotionTakeover());
        assertFalse(policy.mouseMotionTakeover());

        InputBridgeConfig bridge = policy.bridgeConfig(() -> true);
        assertEquals(policy.syntheticKeyCodes(), bridge.allowedKeyCodes());
        assertEquals(2, bridge.maxOwnerAgeTicks(), "owner route freshness is at most 2 ticks");
        assertEquals(InputBridgeConfig.DEFAULT_MAX_EVENTS_PER_TICK, bridge.maxEventsPerTick());

        // Missing RTS codes fall back to default B/G/P.
        PhysicalInputPolicy defaults = PhysicalInputPolicy.of(Set.of(17, 48, 34, 25), Set.of(), Set.of());
        assertEquals(Set.of(17), defaults.syntheticKeyCodes());
        assertTrue(defaults.isRtsKey(48));
        assertTrue(defaults.isRtsKey(34));
        assertTrue(defaults.isRtsKey(25));
        assertFalse(defaults.isForwardablePhysicalKey(48));

        // A policy with no usable movement code is rejected eagerly at install time.
        assertThrows(IllegalArgumentException.class,
                () -> PhysicalInputPolicy.of(Set.of(48, 25), Set.of(48, 25), Set.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PhysicalInputPolicy.of(Set.of(), Set.of(48), Set.of()));
    }
}
