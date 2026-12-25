package com.gtnhrts.rts.automation.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.InputEvent;
import com.gtnhrts.rts.api.nav.InputKind;
import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.nav.SyntheticInputPort;
import org.junit.jupiter.api.Test;

final class ImeYieldRoutingTest {

    @Test
    void everyNonWorldOwnerBlocksSyntheticInputAndReleasesSameTickWithoutTouchingControl() {
        for (InputOwner owner : InputOwner.values()) {
            if (owner == InputOwner.WORLD) continue;
            InputBridgeFixture f = InputBridgeFixture.acquired();
            f.world(2L);
            assertTrue(f.bridge.send(f.key(2, 10), f.control));
            assertTrue(f.bridge.send(f.mouse(2, 0, 1), f.control));
            f.owner(owner, 3L);
            GuardVerdict verdict = f.bridge.onTick(3L, f.control);
            assertFalse(verdict.allowed(), owner.name());
            assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, verdict.code(), owner.name());
            assertTrue(f.bridge.registry().isEmpty(), owner.name());
            assertEquals(java.util.List.of("+10", "-10"), f.keys, owner.name());
            assertEquals(java.util.List.of("+m0", "-m0"), f.buttons, owner.name());
            assertEquals(ControlOwner.AUTO, f.control.owner(), "UI owner change is routed by P107, not bridge state");
            assertEquals(owner, f.lastError().owner());
            ImeYieldPolicy policy = new ImeYieldPolicy();
            assertTrue(policy.blocksSynthetic(InputRouteView.of(owner, 1L, 3L)));
            assertTrue(policy.mustReleaseOnOwnerChange(InputOwner.WORLD, owner));
        }
        assertFalse(new ImeYieldPolicy().blocksSynthetic(InputRouteView.of(InputOwner.WORLD, 1L, 3L)));
    }

    @Test
    void imeComposingEnterCharactersAndTextNeverReachSynthesis() {
        InputBridgeFixture ime = InputBridgeFixture.acquired();
        ime.world(2L);
        ImeYieldPolicy policy = new ImeYieldPolicy();
        assertTrue(policy.isImeEnter(28, InputOwner.IME_COMPOSING, true));
        assertTrue(policy.isImeEnter(13, InputOwner.TEXT_FIELD, true));
        assertFalse(policy.isImeEnter(28, InputOwner.WORLD, true));
        ime.owner(InputOwner.IME_COMPOSING, 2L);
        InputEvent enter = new InputEvent(2L, InputKind.KEY, InputOwner.IME_COMPOSING, 28, 0, 0, 0, true);
        assertFalse(ime.bridge.send(enter, ime.control));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, ime.lastError().code());
        assertEquals("owner-not-world", ime.lastError().reason());
        assertTrue(ime.keys.isEmpty());
        assertTrue(ime.buttons.isEmpty());
        assertEquals(ControlOwner.AUTO, ime.control.owner(), "IME owns input routing, not PlayerControl");

        InputBridgeFixture text = InputBridgeFixture.acquired();
        text.world(2L);
        text.owner(InputOwner.TEXT_FIELD, 2L);
        InputEvent character = new InputEvent(2L, InputKind.CHAR, InputOwner.TEXT_FIELD, 65, 0, 0, 0, true);
        assertFalse(text.bridge.send(character, text.control));
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, text.lastError().code());
        assertEquals(InputOwner.TEXT_FIELD, text.lastError().owner());
        assertTrue(text.keys.isEmpty());
        assertTrue(text.buttons.isEmpty());

        InputBridgeFixture world = InputBridgeFixture.acquired();
        world.world(2L);
        InputEvent rawChar = new InputEvent(2L, InputKind.CHAR, InputOwner.WORLD, 65, 0, 0, 0, true);
        assertFalse(world.bridge.send(rawChar, world.control));
        assertEquals(InputBridgeDiagnostics.UNSUPPORTED, world.lastError().code());
        assertTrue(world.keys.isEmpty());
    }

    @Test
    void serviceOwnerChangeReleasesAndOldLeaseNeedsP019RecheckBeforeNewInput() {
        InputBridgeFixture f = InputBridgeFixture.acquired();
        ControlLease oldLease = f.lease;
        InputBridgeService service = f.newService(event -> false);
        SyntheticInputPort port = service.syntheticInput();
        service.onOwnerChanged(InputOwner.WORLD, 1L, 2L);
        assertTrue(port.send(f.key(2, 10), f.control));
        assertEquals(java.util.List.of("+10"), f.keys);
        assertTrue(service.bridge().pressedKeys().contains(10));

        service.onOwnerChanged(InputOwner.NEI, 2L, 2L);
        assertEquals(java.util.List.of("+10", "-10"), f.keys);
        assertTrue(service.bridge().registry().isEmpty());
        assertTrue(service.diagnostics().errors().stream().anyMatch(e -> e.code().equals(
                InputBridgeDiagnostics.OWNERSHIP_CONFLICT) && e.reason().equals("owner-change")));
        assertEquals(ControlOwner.AUTO, f.control.owner(), "main/P107 reports owner; bridge never changes control");
        assertEquals(oldLease.leaseId(), service.bridge().withheldLeaseId());

        service.onOwnerChanged(InputOwner.WORLD, 3L, 3L);
        GuardVerdict denied = service.onTick(3L);
        assertFalse(denied.allowed());
        assertEquals(InputBridgeDiagnostics.OWNERSHIP_CONFLICT, denied.code());
        assertFalse(port.send(f.key(3, 11), f.control), "old AUTO lease must not silently resume");
        assertFalse(f.keys.contains("+11"));
        assertTrue(service.diagnostics().errors().stream().anyMatch(e -> e.reason().equals("recheck-required")));

        // P019 is the only authority that rechecks/reissues a lease; the test drives that seam externally.
        assertTrue(f.control.releaseAuto(oldLease, 4L));
        ControlLease renewed = f.control.acquireAuto(InputBridgeFixture.TASK, 4L);
        assertNotNull(renewed);
        assertTrue(renewed.leaseId() > oldLease.leaseId());
        service.onOwnerChanged(InputOwner.WORLD, 4L, 5L);
        assertTrue(port.send(f.key(5, 11), f.control));
        assertEquals("+11", f.keys.get(f.keys.size() - 1));
        assertEquals(renewed.leaseId(), f.control.state().lease().leaseId());
    }
}
