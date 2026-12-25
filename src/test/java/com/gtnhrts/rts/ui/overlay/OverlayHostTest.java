package com.gtnhrts.rts.ui.overlay;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.core.runtime.*;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.host.HostViewport;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.text.TextMeasurer;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import java.util.*;
import org.junit.jupiter.api.Test;

final class OverlayHostTest {
    static final PageId PAGE = new PageId("page:overlay-test");
    static final class Fixture {
        final List<DiagnosticEvent> events = new ArrayList<>();
        final UiRuntime runtime;
        final HostViewport viewport;
        final ThemeStyle theme;
        final TextMeasurer text;
        final OverlayViewState state;
        final OverlayHost host;
        Fixture() {
            runtime = new UiRuntime(UiRuntimeConfig.standard(),
                    new SessionView("world", 0, true, UUID.fromString("00000000-0000-0000-0000-000000000113"), "fixture", false, 7L),
                    null, events::add);
            viewport = new HostViewport(events::add);
            viewport.update(1280.0d, 720.0d, 2.0d, 1.0d);
            theme = ThemeStyle.of(DefaultThemes.defaultTokens());
            text = new TextMeasurer() {
                @Override public double width(String s, double scale) { return (s == null ? 0 : s.length()) * 6.0d * scale; }
                @Override public double lineHeight(double scale) { return 10.0d * scale; }
                @Override public double charWidth(int codepoint, double scale) { return 6.0d * scale; }
            };
            state = OverlayViewState.memory();
            host = new OverlayHost(runtime, theme, text, events::add, viewport, state);
        }
        Overlay overlay(String id, OverlayKind kind, Rect bounds, boolean passThrough, double z, Map<String, Object> data) {
            return new Overlay(id, kind, PAGE, false, passThrough, bounds, z, data);
        }
        UiSnapshot snapshot(String revision) {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("anchorX", 0.0d); view.put("anchorY", 0.0d); view.put("anchorZ", 0.0d);
            view.put("screenX", 100.0d); view.put("screenY", 100.0d); view.put("pixelsPerUnit", 2.0d);
            return new UiSnapshot(revision, runtime.snapshot().session(), Map.of(MapProjectionAdapter.SECTION, view));
        }
    }
    private static List<DiagnosticEvent> codes(Fixture f, String code) {
        return f.events.stream().filter(e -> e.reasonCode().equals(code)).toList();
    }

    @Test
    void legalHudPassThroughAndP104OrderAreUsedWithoutRepaintingOrderOrCanvasInvalidOps() {
        Fixture f = new Fixture();
        assertTrue(f.host.publish(f.overlay("hud", OverlayKind.HUD, new Rect(4, 4, 300, 28), true, OverlayZOrder.HUD, Map.of())));
        assertTrue(f.host.publish(f.overlay("island", OverlayKind.ISLAND, new Rect(180, 4, 120, 26), false, OverlayZOrder.ISLAND, Map.of())));
        assertTrue(f.host.publish(f.overlay("note", OverlayKind.NOTIFICATION, new Rect(300, 40, 180, 34), false, OverlayZOrder.NOTIFICATION,
                Map.of("messageKey", "rts.ui.overlay.notification.empty", "severity", "INFO", "createdTick", 1L, "ttlTicks", 5L))));
        List<String> order = f.runtime.layers().overlays().stream().map(Overlay::id).toList();
        assertEquals(List.of("note", "island", "hud"), order);
        assertEquals("overlay:island", f.runtime.layers().interactiveLayerIdsBottomUp().get(0));
        assertFalse(f.runtime.layers().interactiveLayerIdsBottomUp().contains("overlay:hud"));
        DrawList frame = f.host.paint(f.snapshot("1"));
        assertFalse(frame.isEmpty());
        assertTrue(frame.bounds().x() >= 0.0d && frame.bounds().y() >= 0.0d
                && frame.bounds().x() + frame.bounds().w() <= 640.001d
                && frame.bounds().y() + frame.bounds().h() <= 360.001d);
        // Frozen api Overlay rejects pass-through on any non-HUD kind; P113 cannot and must not rewrite it.
        assertThrows(IllegalArgumentException.class, () -> f.overlay("bad-pass", OverlayKind.MAP_MARKER, new Rect(0, 0, 10, 10), true,
                OverlayZOrder.MAP_MARKER, Map.of()));
    }

    @Test
    void misalignedPopupOrModalIsRejectedOrSkippedWithExistingDiagnosticNeverRepaired() {
        Fixture f = new Fixture();
        Overlay badPopup = f.overlay("bad-popup", OverlayKind.POPUP, new Rect(40, 40, 100, 80), false, 800.0d, Map.of());
        assertFalse(f.host.publish(badPopup));
        assertEquals("RTS-UI-003", f.events.get(f.events.size() - 1).reasonCode());
        // A publisher bypassing OverlayHost still must not paint a misaligned modal slot.
        assertTrue(f.runtime.publishOverlay(badPopup));
        f.host.invalidate();
        DrawList frame = f.host.paint(f.snapshot("2"));
        assertTrue(f.host.lastFrameHadDiagnostic("invalidOverlayId"));
        assertTrue(frame.isEmpty());
        assertTrue(f.host.publish(f.overlay("modal", OverlayKind.SCREEN_MODAL, new Rect(100, 50, 200, 150), false,
                OverlayZOrder.SCREEN_MODAL, Map.of())));
        assertFalse(f.host.paint(f.snapshot("3")).isEmpty());
    }

    @Test
    void frameCachesByRevisionViewportAndLocalInvalidation() {
        Fixture f = new Fixture();
        f.host.publish(f.overlay("hud", OverlayKind.HUD, new Rect(4, 4, 300, 28), true, OverlayZOrder.HUD, Map.of()));
        UiSnapshot s = f.snapshot("10");
        DrawList a = f.host.paint(s);
        assertSame(a, f.host.paint(s));
        f.host.publish(f.overlay("island", OverlayKind.ISLAND, new Rect(180, 4, 100, 24), false, OverlayZOrder.ISLAND, Map.of()));
        DrawList b = f.host.paint(s);
        assertNotSame(a, b);
        f.state.setHudEnabled(false);
        // Direct state mutation requires caller invalidation; input actions invalidate through host callback.
        f.host.invalidate();
        DrawList c = f.host.paint(s);
        assertNotSame(b, c);
        f.viewport.update(1920.0d, 1080.0d, 3.0d, 1.0d);
        DrawList d = f.host.paint(s);
        assertNotSame(c, d);
    }

    @Test
    void painterFailureIsCaughtSkipsOverlayAndKeepsPreviousValidFrameWithOneDiagnostic() {
        Fixture f = new Fixture();
        f.host.publish(f.overlay("hud", OverlayKind.HUD, new Rect(4, 4, 300, 28), true, OverlayZOrder.HUD, Map.of()));
        UiSnapshot s1 = f.snapshot("20");
        DrawList good = f.host.paint(s1);
        assertFalse(good.isEmpty());
        Object explosive = new Object() { @Override public String toString() { throw new IllegalStateException("boom"); } };
        Map<String, Object> poison = new LinkedHashMap<>();
        poison.put("x", 10.0d); poison.put("y", 0.0d); poison.put("z", 0.0d); poison.put("markerKind", explosive);
        assertTrue(f.runtime.publishOverlay(f.overlay("poison", OverlayKind.MAP_MARKER, new Rect(0, 0, 500, 300), false,
                OverlayZOrder.MAP_MARKER, poison)));
        f.host.invalidate();
        int before = codes(f, "RTS-UI-001").size();
        DrawList after = f.host.paint(f.snapshot("21"));
        assertEquals(good, after);
        assertEquals(before + 1, codes(f, "RTS-UI-001").size());
        assertTrue(codes(f, "RTS-UI-001").get(before).fields().get("reason").equals("paintFailed"));
    }

    @Test
    void localViewStatePersistsAsExistingPageFiltersAndLifecycleClearsTransientSelection() {
        Fixture f = new Fixture();
        PageStateStore store = new PageStateStore();
        OverlayViewState s1 = OverlayViewState.persisted(store, PAGE, f.events::add);
        s1.setIslandExpanded(true); s1.setMuted(true); s1.setRegionVisible(false); s1.setOreVisible(false);
        s1.selectMarker("overlay:marker-1"); s1.toggleCollapsed("queue");
        OverlayViewState s2 = OverlayViewState.persisted(store, PAGE, f.events::add);
        assertTrue(s2.islandExpanded()); assertTrue(s2.muted()); assertFalse(s2.regionVisible()); assertFalse(s2.oreVisible());
        assertEquals("overlay:marker-1", s2.selectedMarker()); assertTrue(s2.collapsed("queue"));
        assertTrue(store.state(PAGE).filters().keySet().stream().allMatch(k -> k.startsWith("overlay.")));
        assertEquals(1, store.all().size());
        f.state.selectMarker("overlay:marker-1");
        f.host.onWorldChanged();
        assertEquals("", f.state.selectedMarker());
        f.host.onFocusLost(); f.host.onScreenClosed(); f.host.onEmergencyStop();
        assertEquals("", f.host.inputConsumer().hoverId());
        assertEquals("", f.host.inputConsumer().pressedId());
        f.host.close();
        assertFalse(f.host.available());
        assertTrue(f.runtime.inputRouter().unregisterConsumer(com.gtnhrts.rts.api.nav.InputOwner.OVERLAY) == false);
    }
}
