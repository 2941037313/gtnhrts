package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.core.theme.DefaultThemes;
import com.gtnhrts.rts.ui.kit.canvas.Canvas2D;
import com.gtnhrts.rts.ui.kit.canvas.DrawOp;
import com.gtnhrts.rts.ui.kit.hit.HitRegion;
import com.gtnhrts.rts.ui.kit.hit.HitTester;
import com.gtnhrts.rts.ui.kit.layout.Viewport;
import com.gtnhrts.rts.ui.kit.theme.ThemeStyle;
import com.gtnhrts.rts.ui.kit.widget.ButtonModel;
import com.gtnhrts.rts.ui.kit.widget.ButtonPainter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class UiLayoutHitTest {
    @Test void viewportMatrixScreenAndUiAreInverseAndDrawingAndHitShareTransform() {
        double[][] dims = {{480,270},{1280,720},{1920,1080}};
        double[] dprs = {1.0,1.5,2.0};
        for (double[] d : dims) for (double dpr : dprs) {
            Viewport v = Viewport.of(d[0], d[1], 1.0, dpr);
            if ((d[0] == 480 && dpr > 1.0)) { assertTrue(v.fallback()); continue; }
            assertFalse(v.fallback()); assertEquals(dpr, v.pixelsPerUiUnit(), 1e-9);
            assertEquals(d[0] / dpr, v.uiWidth(), 1e-9); assertEquals(d[1] / dpr, v.uiHeight(), 1e-9);
            Viewport.Point s = v.uiToScreen(123.25, 67.5); Viewport.Point p = v.screenToUi(s.x(), s.y());
            assertEquals(123.25, p.x(), 1e-9); assertEquals(67.5, p.y(), 1e-9);
            Rect r = new Rect(10, 20, 30, 40); Rect sr = v.uiRectToScreen(r);
            assertEquals(10 * dpr, sr.x(), 1e-9); assertEquals(30 * dpr, sr.w(), 1e-9);
            Viewport.Point back = v.screenToUi(sr.x() + r.w() * dpr / 2.0, sr.y() + r.h() * dpr / 2.0);
            assertEquals(r.x() + r.w() / 2.0, back.x(), 1e-9);
            Canvas2D c = new Canvas2D(v.uiWidth(), v.uiHeight()); c.fillRect(r, 1);
            assertEquals(sr.x(), v.uiToScreen(c.ops().get(0).rect().x(), 0).x(), 1e-9);
        }
    }

    @Test void viewportInvalidOrTooSmallFallsBackToCenteredMinimumWithCode() {
        for (double[] d : new double[][]{{0,270},{320,180},{1280,720},{Double.NaN,720},{100,100}}) {
            Viewport v = Viewport.of(d[0], d[1], d[0] == 1280 ? Double.NaN : 1.0, 1.0);
            assertTrue(v.fallback()); assertEquals("RTS-UI-007", v.code());
            assertTrue(v.uiWidth() >= 480.0 - 1e-9); assertTrue(v.uiHeight() >= 270.0 - 1e-9);
            double sx = v.offsetX() + v.uiWidth() * v.pixelsPerUiUnit() / 2.0;
            assertEquals(sx / v.pixelsPerUiUnit(), v.screenToUi(sx, v.offsetY()).x(), 1e-9);
        }
        Viewport centered = Viewport.of(1000, 600, 2.0, 1.0); // logical 500x300 is valid, no fallback
        assertFalse(centered.fallback());
        Viewport small = Viewport.of(320, 180, 1.0, 1.0);
        assertEquals(0.0, small.offsetX(), 1e-9); assertEquals(0.0, small.offsetY(), 1e-9);
        assertEquals(480.0, small.uiWidth(), 1e-9); assertEquals(270.0, small.uiHeight(), 1e-9);
    }

    @Test void hitTestingChoosesHighestEnabledVisibleZAndLaterTie() {
        Rect all = new Rect(0, 0, 100, 100);
        HitRegion base = new HitRegion("base", new Rect(0,0,80,80), all, 1, true);
        HitRegion top = new HitRegion("top", new Rect(10,10,60,60), all, 2, true);
        HitRegion tie = new HitRegion("tie", new Rect(30,30,50,50), all, 2, true);
        HitRegion disabled = new HitRegion("off", new Rect(0,0,100,100), all, 9, false);
        HitRegion clipped = new HitRegion("clip", new Rect(0,0,100,100), new Rect(0,0,20,20), 10, true);
        HitTester ht = new HitTester(List.of(base, top, tie, disabled, clipped));
        assertEquals("tie", ht.hit(40,40).orElseThrow().id());
        assertEquals("clip", ht.hit(15,15).orElseThrow().id());
        assertEquals("top", ht.hit(25,25).orElseThrow().id());
        assertEquals("base", ht.hit(5,75).orElseThrow().id());
        assertTrue(ht.hit(90,90).isEmpty());
        assertTrue(ht.hit(5,5).isPresent());
        assertTrue(ht.hit(100,100).isEmpty()); assertTrue(ht.hit(Double.NaN,5).isEmpty());
        assertTrue(new HitTester().hit(1,1).isEmpty());
    }

    @Test void buttonPainterUsesOnlyThemeTokensAndShowsFocusDisabledAndLabels() {
        ThemeStyle style = ThemeStyle.of(DefaultThemes.defaultTokens());
        Set<Integer> allowed = new HashSet<>(style.colors().values()); allowed.add(0);
        ButtonModel primary = new ButtonModel("b", "rts.key", "OK", true, ButtonModel.ButtonVariant.PRIMARY, true, true, true);
        Canvas2D c = new Canvas2D(200, 100);
        ButtonPainter.paint(c, primary, new Rect(10,10,80,30), style, TextLayoutTest.M);
        assertTrue(c.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.FILL_ROUND_RECT && o.color() == style.argb("accent")));
        assertTrue(c.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.STROKE_ROUND_RECT && o.color() == style.argb("focus")));
        assertTrue(c.ops().stream().allMatch(o -> allowed.contains(o.color())));
        assertTrue(c.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.TEXT && o.color() == style.argb("text")));
        Canvas2D d = new Canvas2D(200, 100);
        ButtonModel disabled = new ButtonModel("b", "rts.key", "NO", false, ButtonModel.ButtonVariant.DANGER, true, true, false);
        ButtonPainter.paint(d, disabled, new Rect(10,10,80,30), style, TextLayoutTest.M);
        assertFalse(d.ops().stream().anyMatch(o -> o.color() == style.argb("danger")));
        assertTrue(d.ops().stream().anyMatch(o -> o.kind() == DrawOp.DrawOpKind.TEXT && o.color() == style.argb("text.muted")));
        Canvas2D empty = new Canvas2D(); ButtonPainter.paint(empty, primary, new Rect(0,0,0,0), style, TextLayoutTest.M); assertTrue(empty.ops().isEmpty());
    }
}
