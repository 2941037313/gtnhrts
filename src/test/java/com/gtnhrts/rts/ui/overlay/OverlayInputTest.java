package com.gtnhrts.rts.ui.overlay;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.nav.InputOwner;
import com.gtnhrts.rts.api.ui.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.lwjgl.input.Keyboard;

final class OverlayInputTest {
    private static UiInputEvent mouse(UiInputKind kind, int x, int y) {
        return new UiInputEvent(kind, 0, '\0', x, y, 0, 0, 0, false, "");
    }
    private static UiInputEvent key(int code) {
        return new UiInputEvent(UiInputKind.KEY_DOWN, code, '\0', 0, 0, -1, 0, 0, false, "");
    }
    private static Overlay island() {
        return new Overlay("island", OverlayKind.ISLAND, OverlayHostTest.PAGE, false, false,
                new Rect(180, 4, 120, 26), OverlayZOrder.ISLAND, Map.of("titleKey", "rts.ui.overlay.island.session"));
    }
    private static Overlay notification() {
        return new Overlay("note", OverlayKind.NOTIFICATION, OverlayHostTest.PAGE, false, false,
                new Rect(300, 20, 180, 32), OverlayZOrder.NOTIFICATION,
                Map.of("messageKey", "rts.ui.overlay.notification.empty", "severity", "INFO", "createdTick", 0L, "ttlTicks", 20L));
    }
    private static Overlay marker() {
        return new Overlay("marker", OverlayKind.MAP_MARKER, OverlayHostTest.PAGE, false, false,
                new Rect(150, 160, 16, 16), OverlayZOrder.MAP_MARKER, Map.of("x", 5.0d, "y", 64.0d, "z", 0.0d));
    }
    @Test
    void islandClickTogglesLocalStateAndEscClosesOnlyTopInteractiveOverlay() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        assertTrue(f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10)).owner() == InputOwner.WORLD);
        assertTrue(f.host.publish(island()));
        UiInputReply down = f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10));
        assertTrue(down.handled()); assertEquals(InputOwner.OVERLAY, down.owner()); assertTrue(down.capturePointer());
        assertFalse(down.blockWorld()); assertTrue(down.stopPropagation());
        UiInputReply up = f.runtime.onInput(mouse(UiInputKind.MOUSE_UP, 200, 10));
        assertTrue(up.handled()); assertTrue(up.releasePointer());
        assertTrue(f.state.islandExpanded());
        assertEquals("", f.host.inputConsumer().pressedId());
        UiInputReply esc = f.runtime.onInput(key(Keyboard.KEY_ESCAPE));
        assertTrue(esc.handled()); assertEquals(InputOwner.OVERLAY, esc.owner()); assertTrue(esc.releasePointer());
        assertTrue(f.runtime.layers().overlays().isEmpty());
        assertEquals("", f.state.selectedMarker());
    }

    @Test
    void realLwjglEscClosesInteractiveOverlaysOneLayerAtATimeAndLegacy256IsInert() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        assertTrue(f.host.publish(marker()));
        assertTrue(f.host.publish(island()));
        assertTrue(f.host.publish(notification()));
        assertEquals(List.of("note", "island", "marker"),
                f.runtime.layers().overlays().stream().map(Overlay::id).toList());
        // The old AWT-style 256 (not an LWJGL keyboard code) must not consume Esc or close anything.
        UiInputReply legacy = f.host.inputConsumer().handle(InputOwner.OVERLAY, key(256), null);
        assertFalse(legacy.handled(), "legacy keyCode 256 is inert; real Esc is LWJGL KEY_ESCAPE=1");
        assertEquals(3, f.runtime.layers().overlays().size());
        for (String expectedTop : List.of("note", "island", "marker")) {
            assertEquals(expectedTop, f.runtime.layers().topInteractive().orElseThrow().id());
            UiInputReply esc = f.runtime.onInput(key(Keyboard.KEY_ESCAPE));
            assertTrue(esc.handled());
            assertEquals(InputOwner.OVERLAY, esc.owner());
            assertTrue(esc.releasePointer());
            assertFalse(f.runtime.layers().overlays().stream().anyMatch(o -> o.id().equals(expectedTop)),
                    "Esc closes only the top interactive overlay: " + expectedTop);
        }
        assertTrue(f.runtime.layers().overlays().isEmpty());
        UiInputReply noLayer = f.runtime.onInput(key(Keyboard.KEY_ESCAPE));
        assertFalse(noLayer.handled(), "with no interactive overlay left Esc falls through to the host");
        assertEquals(InputOwner.WORLD, noLayer.owner());
    }
    @Test
    void markerSelectsLocallyAndNotificationCloseRemovesItsOwnLayer() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        assertTrue(f.host.publish(marker()));
        UiInputReply down = f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 158, 168));
        assertTrue(down.handled());
        UiInputReply up = f.runtime.onInput(mouse(UiInputKind.MOUSE_UP, 158, 168));
        assertTrue(up.handled());
        assertEquals("marker", f.state.selectedMarker());
        f.runtime.clearOverlays(OverlayHostTest.PAGE);
        f.host.invalidate();
        assertTrue(f.host.publish(notification()));
        // The close box is the top-right 18px square inset by the painter's padding.
        UiInputReply click = f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 466, 34));
        assertTrue(click.handled());
        f.runtime.onInput(mouse(UiInputKind.MOUSE_UP, 466, 34));
        assertTrue(f.runtime.layers().overlays().isEmpty());
        assertEquals("", f.host.inputConsumer().hoverId());
        assertEquals("", f.host.inputConsumer().pressedId());
        // Blank notification body is not silently routed to a page by P104; no business command exists.
        f.host.publish(notification());
        UiInputReply blank = f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 320, 30));
        assertFalse(blank.handled());
        assertEquals(1, f.runtime.layers().overlays().size());
    }
    @Test
    void focusLostScreenCloseDimensionAndEmergencyStopReleasePressHoverAndSelection() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        f.host.publish(island());
        f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10));
        assertFalse(f.host.inputConsumer().pressedId().isEmpty());
        f.host.onFocusLost();
        assertEquals("", f.host.inputConsumer().pressedId());
        assertEquals("", f.host.inputConsumer().hoverId());
        assertFalse(f.runtime.inputRouter().pressed());
        assertFalse(f.runtime.inputRouter().pointerCaptured());
        f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10));
        f.host.onScreenClosed();
        assertEquals("", f.host.inputConsumer().pressedId());
        assertFalse(f.runtime.inputRouter().pressed());
        f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10));
        f.state.selectMarker("marker");
        f.host.onDimensionChanged();
        assertEquals("", f.state.selectedMarker());
        assertEquals("", f.host.inputConsumer().pressedId());
        f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 200, 10));
        f.host.onEmergencyStop();
        assertEquals("", f.host.inputConsumer().pressedId());
        assertFalse(f.runtime.inputRouter().pressed());
        assertEquals(1, f.runtime.layers().overlays().size(), "cleanup releases input but does not close unrelated layers");
    }
    @Test
    void hudPassThroughWorldInputAndHigherOwnersNeverEnterOverlayConsumer() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        f.host.publish(new Overlay("hud", OverlayKind.HUD, OverlayHostTest.PAGE, false, true,
                new Rect(4, 4, 300, 28), OverlayZOrder.HUD, Map.of()));
        UiInputReply world = f.runtime.onInput(mouse(UiInputKind.MOUSE_DOWN, 20, 10));
        assertFalse(world.handled());
        assertEquals(InputOwner.WORLD, world.owner());
        assertEquals("", f.host.inputConsumer().hoverId());
        UiInputReply notOurs = f.host.inputConsumer().handle(InputOwner.TEXT_FIELD, mouse(UiInputKind.MOUSE_DOWN, 20, 10), null);
        assertFalse(notOurs.handled());
        assertFalse(notOurs.capturePointer());
        assertFalse(notOurs.stopPropagation());
        // Hover only enters interactive top layers; HUD pass-through is never reported as hit.
        UiInputReply move = f.runtime.onInput(mouse(UiInputKind.MOUSE_MOVE, 20, 10));
        assertEquals(InputOwner.WORLD, move.owner());
        assertEquals("", f.host.inputConsumer().hoverId());
        f.host.close();
        assertFalse(f.host.available());
        assertFalse(f.runtime.inputRouter().hasConsumer(InputOwner.OVERLAY));
    }
}
