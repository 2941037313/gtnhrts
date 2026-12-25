package com.gtnhrts.rts.ui.overlay;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.ui.*;
import com.gtnhrts.rts.ui.host.HostViewport;
import com.gtnhrts.rts.ui.kit.canvas.DrawList;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import java.util.*;
import org.junit.jupiter.api.Test;

final class OverlayMapProjectionTest {
    private static Map<String, Object> view(double scale) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("anchorX", 10.0d); m.put("anchorY", 64.0d); m.put("anchorZ", -5.0d);
        m.put("screenX", 140.0d); m.put("screenY", 160.0d); m.put("pixelsPerUnit", scale);
        m.put("verticalScale", 1.5d);
        return m;
    }
    private static UiSnapshot snapshot(OverlayHostTest.Fixture f, String rev, Map<String, Object> view, boolean include) {
        Map<String, Object> sections = include ? Map.of(MapProjectionAdapter.SECTION, view) : Map.of();
        return new UiSnapshot(rev, f.runtime.snapshot().session(), sections);
    }
    private static Map<String, Object> point(double x, double y, double z) {
        return Map.of("x", x, "y", y, "z", z);
    }
    private static Map<String, Object> fullRectData(String key, double x, double y, double z) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("x", x); d.put("y", y); d.put("z", z); d.put("textKey", key); d.put("markerKind", "MARKER");
        return d;
    }

    @Test
    void projectionRoundTripsAcrossViewportsDprAndAnchorHeightsAndRejectsInvalidView() {
        double[][] frames = {{480, 270, 1, 1}, {1280, 720, 2, 1}, {1920, 1080, 3, 1}, {1920, 1080, 2, 2}};
        for (double[] c : frames) {
            HostViewport hv = new HostViewport(e -> { });
            Viewport vp = hv.update(c[0], c[1], c[2], c[3]);
            assertFalse(vp.fallback());
            Map<String, Object> v = view(2.5);
            Map<String, Object> sections = Map.of(MapProjectionAdapter.SECTION, v);
            MapProjectionAdapter projection = MapProjectionAdapter.fromSections(sections, vp);
            for (double[] world : new double[][]{{10, 64, -5}, {17.5, 63.25, 3.5}, {0, 70, 0}}) {
                double[] screen = projection.worldToScreen(world[0], world[1], world[2]);
                assertEquals(3, screen.length);
                double[] back = projection.screenToWorld(screen[0], screen[1], world[1]);
                assertEquals(3, back.length);
                assertEquals(world[0], back[0], 1e-9);
                assertEquals(world[1], back[1], 1e-9);
                assertEquals(world[2], back[2], 1e-9);
            }
            assertEquals(vp.uiWidth(), projection.bounds().w());
            assertEquals(vp.uiHeight(), projection.bounds().h());
        }
        HostViewport hv = new HostViewport(e -> { });
        Viewport small = hv.update(1280, 720, 2, 1.5);
        assertTrue(small.fallback());
        assertThrows(IllegalArgumentException.class, () -> MapProjectionAdapter.fromSections(Map.of(MapProjectionAdapter.SECTION, view(1)), small));
        Viewport valid = new HostViewport(e -> { }).update(480, 270, 1, 1);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> MapProjectionAdapter.fromSections(Map.of(), valid)).getMessage().startsWith("RTS-UI-007"));
        Map<String, Object> unknown = new LinkedHashMap<>(view(1)); unknown.put("unknown", true);
        assertThrows(IllegalArgumentException.class, () -> MapProjectionAdapter.fromSections(Map.of(MapProjectionAdapter.SECTION, unknown), valid));
        Map<String, Object> badScale = new LinkedHashMap<>(view(0)); badScale.put("pixelsPerUnit", 0.0d);
        assertThrows(IllegalArgumentException.class, () -> MapProjectionAdapter.fromSections(Map.of(MapProjectionAdapter.SECTION, badScale), valid));
    }

    @Test
    void allMapPaintersUseOneProjectionAndStayInsideViewport() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        Map<String, Object> region = new LinkedHashMap<>();
        region.put("points", List.of(point(10, 64, 0), point(20, 64, 0), point(20, 64, 10)));
        f.host.publish(f.overlay("region", OverlayKind.MAP_REGION, new Rect(0, 0, 640, 360), false, OverlayZOrder.MAP_REGION, region));
        f.host.publish(f.overlay("path", OverlayKind.MAP_PATH, new Rect(0, 0, 640, 360), false, OverlayZOrder.MAP_PATH,
                Map.of("points", List.of(point(10, 64, 0), point(10, 64, 12), point(20, 64, 12)))));
        f.host.publish(f.overlay("marker", OverlayKind.MAP_MARKER, new Rect(150, 160, 16, 16), false, OverlayZOrder.MAP_MARKER,
                fullRectData("rts.ui.overlay.map.marker", 15, 64, 5)));
        f.host.publish(f.overlay("label", OverlayKind.MAP_LABEL, new Rect(120, 100, 120, 28), false, OverlayZOrder.MAP_LABEL,
                fullRectData("rts.ui.overlay.map.label", 15, 64, 5)));
        for (String state : List.of("PLAN", "MISSING", "BLOCKED", "MISMATCH")) {
            f.host.publish(f.overlay("proj-" + state, OverlayKind.MAP_MARKER, new Rect(10, 200, 130, 24), false,
                    OverlayZOrder.MAP_MARKER, Map.of("state", state, "markerKind", "PROJECTION")));
        }
        DrawList frame = f.host.paint(f.snapshot("1"));
        assertFalse(frame.isEmpty());
        Rect bounds = frame.bounds();
        assertTrue(bounds.x() >= -0.001d && bounds.y() >= -0.001d && bounds.x() + bounds.w() <= 640.001d && bounds.y() + bounds.h() <= 360.001d);
        assertTrue(f.host.lastFrameBudget().markersDrawn() >= 5);
        assertTrue(f.host.lastFrameBudget().pathPointsDrawn() >= 5);
        // Toggle map layers off locally: only state changes, projection/data are not recomputed.
        f.state.setRegionVisible(false); f.state.setPathVisible(false); f.state.setMarkerVisible(false); f.state.setLabelVisible(false);
        f.host.invalidate();
        DrawList hidden = f.host.paint(f.snapshot("2"));
        assertTrue(hidden.isEmpty());
    }

    @Test
    void missingInvalidOrUnknownProjectionSkipsMapWith007AndRecoversOnNextSnapshot() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        f.host.publish(f.overlay("marker", OverlayKind.MAP_MARKER, new Rect(0, 0, 640, 360), false, OverlayZOrder.MAP_MARKER,
                fullRectData("rts.ui.overlay.map.marker", 10, 64, 0)));
        DrawList missing = f.host.paint(snapshot(f, "missing", view(2), false));
        assertTrue(missing.isEmpty());
        assertTrue(f.host.lastFrameHadDiagnostic("mapUnavailable"));
        assertTrue(f.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-007")));
        DrawList recovered = f.host.paint(snapshot(f, "valid", view(2), true));
        assertFalse(recovered.isEmpty());
        // A fresh host without a viewport never guesses UI coordinates and fails closed with 007.
        HostViewport unset = new HostViewport(e -> { });
        List<com.gtnhrts.rts.api.diag.DiagnosticEvent> events = new ArrayList<>();
        OverlayHost fresh = new OverlayHost(f.runtime, f.theme, f.text, events::add, unset, OverlayViewState.memory());
        assertTrue(fresh.paint(snapshot(f, "unset", view(2), true)).isEmpty());
        assertTrue(events.stream().anyMatch(e -> e.reasonCode().equals("RTS-UI-007")));
    }

    @Test
    void pathAndMarkerBudgetsTruncateDeterministicallyAndOutsideMarkersEmitNoOps() {
        OverlayHostTest.Fixture f = new OverlayHostTest.Fixture();
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 2050; i++) many.add(point(10 + (i % 40) * 0.1d, 64, (i % 30) * 0.1d));
        Map<String, Object> path = new LinkedHashMap<>();
        path.put("points", many);
        f.host.publish(f.overlay("long-path", OverlayKind.MAP_PATH, new Rect(0, 0, 640, 360), false, OverlayZOrder.MAP_PATH, path));
        DrawList frame = f.host.paint(f.snapshot("budget"));
        assertFalse(frame.isEmpty());
        assertEquals(OverlayFrameBudget.DEFAULT_MAX_PATH_POINTS, f.host.lastFrameBudget().pathPointsDrawn());
        assertTrue(f.host.lastFrameBudget().truncated());
        assertTrue(f.host.lastFrameHadDiagnostic("frameTruncated"));
        // A projected marker far outside the viewport contributes no draw command.
        OverlayHostTest.Fixture g = new OverlayHostTest.Fixture();
        g.host.publish(g.overlay("outside", OverlayKind.MAP_MARKER, new Rect(0, 0, 640, 360), false, OverlayZOrder.MAP_MARKER,
                fullRectData("rts.ui.overlay.map.marker", 100000, 64, 0)));
        DrawList outside = g.host.paint(g.snapshot("outside"));
        assertTrue(outside.ops().stream().noneMatch(op -> op.kind() != com.gtnhrts.rts.ui.kit.canvas.DrawOp.DrawOpKind.PUSH_CLIP
                && op.kind() != com.gtnhrts.rts.ui.kit.canvas.DrawOp.DrawOpKind.POP_CLIP));
        assertEquals(0, g.host.lastFrameBudget().markersDrawn());
    }
}
