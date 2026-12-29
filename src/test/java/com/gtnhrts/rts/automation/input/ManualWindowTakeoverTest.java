package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Window classification through the injected auto-window probe: a player window yields ownership and
 * is never closed or auto-resumed, an automation window keeps AUTO and its lease, and a screen
 * opened on top of an automation container is player-owned. World exit yields WORLD_EXIT.
 */
final class ManualWindowTakeoverTest {

    @Test
    void manualWindowYieldsToPlayerAndIsNeitherClosedNorAutoResumed() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));
        assertEquals(List.of("+17"), h.keys);

        // Player opens a screen while AUTO (probe says it is not automation-owned).
        h.autoWindowProbe.set(false);
        assertFalse(h.adapter.onWindowOpened(2L), "probe=false classifies a player window");
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, h.control.reason());
        assertEquals(2L, h.control.sinceTick());
        assertNull(h.control.state().lease());
        assertEquals(List.of("+17", "-17"), h.keys, "synthetic keys are released in the same tick");
        assertTrue(h.buttons.isEmpty());
        assertTrue(h.live.bridge().registry().isEmpty());
        assertEquals(h.lease.leaseId(), h.live.bridge().withheldLeaseId());
        assertFalse(h.adapter.automationWindowOpen(), "player window is not latched as automation-owned");
        assertTrue(h.adapter.screenOpen());
        // Route is refreshed at the open event, before Minecraft.currentScreen flips.
        assertEquals(InputOwner.PAGE, h.live.ownerSource().currentOwner());

        // While the player window is open the route is PAGE and nothing resumes; the adapter never
        // calls displayGuiScreen/close, so the player's window stays untouched.
        h.tick(2L);
        h.tick(3L);
        assertEquals(InputOwner.PAGE, h.live.ownerSource().currentOwner());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, h.control.reason());
        assertEquals(2L, h.control.sinceTick(), "no takeover transition happens while the window is open");
        assertTrue(h.diagnostics().errors().isEmpty(), "manual yield is not an ownership conflict");
        assertFalse(h.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.YIELDED, h.lastError().code());
        assertEquals(List.of("+17", "-17"), h.keys);

        // Closing the player window: ownership stays with the player and nothing auto-resumes.
        h.adapter.onWindowClosed(4L);
        assertFalse(h.adapter.screenOpen());
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner(),
                "route is refreshed to WORLD at the close event");
        h.tick(4L);
        h.tick(5L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, h.control.reason());
        assertEquals(2L, h.control.sinceTick());
        assertFalse(h.control.canAutoRun());
        assertEquals(1, h.diagnostics().errors().stream().filter(e -> e.code().equals(
                InputBridgeDiagnostics.YIELDED)).count(), "only the explicit blocked send is recorded");

        // Only an explicit re-arm + P019 recheck lets automation run again.
        assertTrue(h.live.rearmAfterPlayer(6L));
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertNull(h.control.state().lease());
        com.gtnhrts.rts.api.nav.ControlLease renewed = h.control.acquireAuto(InputWiringHarness.TASK, 6L);
        assertNotNull(renewed);
        assertTrue(renewed.leaseId() > h.lease.leaseId());
        h.tick(6L);
        assertTrue(h.live.lastVerdict().allowed());
        assertNull(h.live.bridge().withheldLeaseId());
        assertTrue(h.pressSyntheticKey(6L, InputWiringHarness.KEY_LEFT));
        assertEquals("+30", h.keys.get(h.keys.size() - 1));
    }

    @Test
    void automationWindowKeepsAutoReleasesSyntheticAndDoesNotPoisonTheLease() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));
        assertEquals(List.of("+17"), h.keys);

        // Automation opens its own container: probe=true, no other screen was open.
        h.autoWindowProbe.set(true);
        assertTrue(h.adapter.onWindowOpened(2L), "probe=true classifies an automation window");
        assertEquals(ControlOwner.AUTO, h.control.owner(), "automation window never yields ownership");
        assertEquals(PlayerControl.Reason.NONE, h.control.reason());
        assertEquals(h.lease.leaseId(), h.control.state().lease().leaseId(), "the AUTO lease survives");
        assertEquals(List.of("+17", "-17"), h.keys, "synthetic movement is released behind the GUI");
        assertTrue(h.live.bridge().registry().isEmpty());
        assertNull(h.live.bridge().withheldLeaseId(), "auto-window release must not withhold the lease");
        assertTrue(h.adapter.automationWindowOpen());
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner(), "automation owns the input route");

        // Route stays WORLD while the automation owns the container; guard validates the lease.
        h.tick(2L);
        h.tick(3L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertTrue(h.live.lastVerdict().allowed());
        assertTrue(h.diagnostics().errors().isEmpty(), "automation window produces no ownership conflict");

        // Closing the automation window keeps AUTO and the same lease; no re-arm is needed.
        h.adapter.onWindowClosed(4L);
        assertFalse(h.adapter.automationWindowOpen());
        h.tick(4L);
        assertTrue(h.live.lastVerdict().allowed());
        assertNull(h.live.bridge().withheldLeaseId());
        assertTrue(h.pressSyntheticKey(4L, InputWiringHarness.KEY_LEFT), "same lease still usable after close");
        assertEquals("+30", h.keys.get(h.keys.size() - 1));
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(h.lease.leaseId(), h.control.state().lease().leaseId());
    }

    @Test
    void screenOpenedOnTopOfAutomationContainerIsPlayerOwned() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));

        h.autoWindowProbe.set(true);
        assertTrue(h.adapter.onWindowOpened(2L));
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertTrue(h.adapter.automationWindowOpen());

        // A foreign screen (e.g. NEI) opens on top while the probe still reports the automation
        // session underneath: it must be treated as player-owned rather than as the auto window.
        assertFalse(h.adapter.onWindowOpened(3L), "a screen opened while a screen is open is player-owned");
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, h.control.reason());
        assertEquals(3L, h.control.sinceTick());
        assertFalse(h.adapter.automationWindowOpen());
        assertEquals(InputOwner.PAGE, h.adapter.routeOwner(true));
        h.tick(3L);
        assertEquals(InputOwner.PAGE, h.live.ownerSource().currentOwner());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(List.of("+17", "-17"), h.keys,
                "auto window released +17 and the overlay yielded without extra presses");
    }

    @Test
    void worldExitRequestsWorldExitReleasesAndNeverAutoResumes() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));
        assertEquals(List.of("+17"), h.keys);

        h.worldPresent = false;
        h.adapter.onWorldExit(2L);
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.WORLD_EXIT, h.control.reason());
        assertEquals(2L, h.control.sinceTick());
        assertNull(h.control.state().lease());
        assertEquals(List.of("+17", "-17"), h.keys, "world exit releases synthetic input immediately");
        assertTrue(h.live.bridge().registry().isEmpty());

        h.tick(2L);
        assertFalse(h.live.ownerSource().current().available(), "no world layer = unavailable route view");
        h.tick(3L);
        assertFalse(h.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT));
        assertEquals(InputBridgeDiagnostics.CANCELLED, h.lastError().code());
        assertEquals("stopped-or-cancelled", h.lastError().reason());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner(), "world exit never auto-resumes");

        // Re-entering a world keeps waiting for the player; only explicit re-arm + new lease resumes.
        h.worldPresent = true;
        h.tick(4L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertTrue(h.live.rearmAfterPlayer(5L));
        com.gtnhrts.rts.api.nav.ControlLease renewed = h.control.acquireAuto(InputWiringHarness.TASK, 5L);
        assertNotNull(renewed);
        h.tick(5L);
        assertTrue(h.live.lastVerdict().allowed());
        assertTrue(h.pressSyntheticKey(5L, InputWiringHarness.KEY_LEFT));
        assertEquals("+30", h.keys.get(h.keys.size() - 1));
    }

    @Test
    void transientLoadingScreenNeverYieldsAndKeepsRouteWorld() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        assertTrue(h.pressSyntheticKey(1L, InputWiringHarness.KEY_FORWARD));

        // Vanilla loading screens (terrain download on every world join / dimension change, end
        // credits) are neither automation nor player windows: a fresh join must keep AUTO.
        h.adapter.onTransientWindowOpened(2L);
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertEquals(PlayerControl.Reason.NONE, h.control.reason());
        assertEquals(h.lease.leaseId(), h.control.state().lease().leaseId());
        assertEquals(List.of("+17", "-17"), h.keys, "synthetic input is released behind the loading screen");
        assertTrue(h.live.bridge().registry().isEmpty());
        assertNull(h.live.bridge().withheldLeaseId(), "loading screen never withholds the lease");
        assertTrue(h.adapter.transientWindowOpen());
        assertFalse(h.adapter.automationWindowOpen());
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());

        h.tick(2L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertTrue(h.live.lastVerdict().allowed());
        assertTrue(h.diagnostics().errors().isEmpty(), "transient loading screen is not an ownership conflict");

        h.adapter.onWindowClosed(3L);
        assertFalse(h.adapter.transientWindowOpen());
        h.tick(3L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        assertEquals(ControlOwner.AUTO, h.control.owner());
        assertTrue(h.pressSyntheticKey(3L, InputWiringHarness.KEY_LEFT), "same lease keeps working after load");
        assertEquals("+30", h.keys.get(h.keys.size() - 1));
    }

    @Test
    void rearmingWhilePlayerWindowStillOpenStaysFailClosed() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        h.autoWindowProbe.set(false);
        assertFalse(h.adapter.onWindowOpened(2L));
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());

        // An explicit re-arm while the player's window is still open must not let automation drive.
        assertTrue(h.live.rearmAfterPlayer(2L));
        assertEquals(ControlOwner.AUTO, h.control.owner());
        com.gtnhrts.rts.api.nav.ControlLease renewed = h.control.acquireAuto(InputWiringHarness.TASK, 2L);
        assertNotNull(renewed);
        h.tick(3L);
        assertEquals(InputOwner.PAGE, h.live.ownerSource().currentOwner());
        assertFalse(h.pressSyntheticKey(3L, InputWiringHarness.KEY_FORWARD), "synthetic world input fails closed");
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, h.lastError().code());
        // The per-tick route change and the guard's owner-not-world share (tick, code), so the first
        // diagnostic recorded for that tick wins; either reason is the same fail-closed conflict.
        assertTrue(h.lastError().reason().equals("owner-change") || h.lastError().reason().equals("owner-not-world"),
                "unexpected reason " + h.lastError().reason());
        assertTrue(h.keys.isEmpty(), "nothing reaches the sink behind a player-owned window");

        // Once the screen closes the route returns to WORLD and the same lease can continue.
        h.adapter.onWindowClosed(4L);
        assertEquals(InputOwner.WORLD, h.live.ownerSource().currentOwner());
        h.tick(4L);
        assertTrue(h.live.lastVerdict().allowed());
        assertTrue(h.pressSyntheticKey(4L, InputWiringHarness.KEY_FORWARD));
        assertEquals(List.of("+17"), h.keys);
    }

    @Test
    void manualWindowNeverReArmsPausedOrStoppedOwners() {
        InputWiringHarness paused = new InputWiringHarness().acquired();
        paused.tick(1L);
        paused.control.requestPause(PlayerControl.Reason.USER_PAUSE, 2L);
        paused.autoWindowProbe.set(false);
        assertFalse(paused.adapter.onWindowOpened(2L));
        assertEquals(ControlOwner.PAUSED, paused.control.owner());
        assertEquals(PlayerControl.Reason.USER_PAUSE, paused.control.reason());
        assertEquals(List.of(), paused.keys);

        InputWiringHarness stopped = new InputWiringHarness().acquired();
        stopped.tick(1L);
        stopped.control.requestEmergencyStop(2L);
        stopped.autoWindowProbe.set(false);
        assertFalse(stopped.adapter.onWindowOpened(2L));
        assertEquals(ControlOwner.STOPPED, stopped.control.owner());
        assertEquals(PlayerControl.Reason.EMERGENCY_STOP, stopped.control.reason());
        assertFalse(stopped.live.rearmAfterPlayer(3L));
    }

    @Test
    void manualWindowProbeFailureFailsSafeToPlayerOwnership() {
        InputWiringHarness h = new InputWiringHarness().acquired();
        h.tick(1L);
        ForgeInputAdapter failing = new ForgeInputAdapter(h.policy, h.live, () -> {
            throw new IllegalStateException("window executor unavailable");
        });
        assertFalse(failing.onWindowOpened(2L), "a throwing probe must not claim the window as automation");
        assertEquals(ControlOwner.WAITING_PLAYER, h.control.owner());
        assertEquals(PlayerControl.Reason.GUI_OPEN, h.control.reason());
        assertEquals(InputOwner.PAGE, failing.routeOwner(true));
    }
}
