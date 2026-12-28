package com.gtnhrts.rts.ui.compat.nei;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.page.recipe.RecipeLayout;
import org.junit.jupiter.api.Test;

final class NeiLayoutTest {
    @Test
    void absentOrHiddenNeiKeepsFullViewportForR2AndDisablesNoHitArea() {
        Rect viewport = new Rect(0, 0, 1280, 720);
        NeiLayout.Geometry hidden = NeiLayout.compute(viewport, NeiLayout.Panel.hidden());
        assertFalse(hidden.reserved());
        assertFalse(hidden.invalid());
        assertFalse(hidden.collapsed());
        assertEquals(viewport, hidden.r2());
        assertEquals(RecipeLayout.Mode.WIDE_DUAL, hidden.r2Layout().mode());
        assertEquals(NeiLayout.Region.R2, NeiLayout.hit(hidden, 640, 360));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(hidden, 1280, 360), "right edge is exclusive");
        NeiLayout.Geometry absent = NeiLayout.compute(viewport, null);
        assertFalse(absent.reserved());
        assertEquals(viewport, absent.r2());
    }

    @Test
    void rightPanelReservesAndHitTestMatchesDrawnRectanglesWithoutOverlap() {
        Rect viewport = new Rect(0, 0, 1280, 720);
        NeiLayout.Geometry geometry = NeiLayout.compute(viewport, NeiLayout.Panel.right(200));
        assertTrue(geometry.reserved());
        assertFalse(geometry.collapsed());
        assertEquals(new Rect(0, 0, 1080, 720), geometry.r2());
        assertEquals(new Rect(1080, 0, 200, 720), geometry.nei());
        assertFalse(NeiLayout.overlaps(geometry.r2(), geometry.nei()));
        assertEquals(RecipeLayout.Mode.WIDE_DUAL, geometry.r2Layout().mode());
        assertEquals(NeiLayout.Region.R2, NeiLayout.hit(geometry, 1079.9, 100));
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 1080, 100),
                "shared boundary belongs to reserved NEI, not R2");
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 1200, 500));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(geometry, 1280, 500));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(geometry, -1, 10));
        assertEquals(NeiLayout.Region.R2, NeiLayout.hit(geometry, 0, 0));
    }

    @Test
    void leftPanelReservesAtLeftAndKeepsR2BoundsInsideViewport() {
        Rect viewport = new Rect(20, 10, 1280, 720);
        NeiLayout.Geometry geometry = NeiLayout.compute(viewport, NeiLayout.Panel.left(200));
        assertEquals(new Rect(20, 10, 200, 720), geometry.nei());
        assertEquals(new Rect(220, 10, 1080, 720), geometry.r2());
        assertFalse(NeiLayout.overlaps(geometry.r2(), geometry.nei()));
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 20, 10));
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 219, 100));
        assertEquals(NeiLayout.Region.R2, NeiLayout.hit(geometry, 220, 100));
        assertTrue(geometry.r2Layout().primary().x() >= geometry.r2().x());
        assertTrue(geometry.r2Layout().detail().x() + geometry.r2Layout().detail().w()
                <= geometry.r2().x() + geometry.r2().w() + 0.0001);
        assertFalse(NeiLayout.overlaps(geometry.r2Layout().primary(), geometry.nei()));
        assertFalse(NeiLayout.overlaps(geometry.r2Layout().detail(), geometry.nei()));
    }

    @Test
    void narrowWindowPagesInsteadOfShrinkingIntoOverlap() {
        Rect viewport = new Rect(0, 0, 480, 270);
        NeiLayout.Geometry geometry = NeiLayout.compute(viewport, NeiLayout.Panel.right(120));
        assertEquals(360.0, geometry.r2().w(), 0.0001);
        assertEquals(RecipeLayout.Mode.NARROW_PAGED, geometry.r2Layout().mode());
        assertTrue(geometry.paged());
        assertFalse(geometry.collapsed());
        assertFalse(NeiLayout.overlaps(geometry.r2(), geometry.nei()));
        assertTrue(geometry.r2().x() >= viewport.x() && geometry.r2().x() + geometry.r2().w() <= viewport.x() + viewport.w());
        assertTrue(geometry.r2Layout().primary().w() > 0);
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 470, 260));
        assertEquals(NeiLayout.Region.R2, NeiLayout.hit(geometry, 10, 10));
        // Without NEI the same 480x270 window remains a full-width narrow page, not misaligned.
        NeiLayout.Geometry noNei = NeiLayout.compute(viewport, NeiLayout.Panel.hidden());
        assertEquals(viewport, noNei.r2());
        assertTrue(noNei.paged());
    }

    @Test
    void scaledWidthsStayInsideSharedViewportWithoutOverlap() {
        Rect viewport = new Rect(0, 0, 1920, 1080);
        double previousRight = Double.MAX_VALUE;
        for (double scale : new double[] {1.0, 1.5, 2.0}) {
            double width = NeiLayout.scaledWidth(120, scale);
            assertEquals(120 * scale, width, 0.0001);
            NeiLayout.Geometry geometry = NeiLayout.compute(viewport, NeiLayout.Panel.right(width));
            assertFalse(NeiLayout.overlaps(geometry.r2(), geometry.nei()));
            assertEquals(viewport.w() - width, geometry.r2().w(), 0.0001);
            assertEquals(viewport.w() - width, geometry.nei().x(), 0.0001);
            assertEquals(RecipeLayout.Mode.WIDE_DUAL, geometry.r2Layout().mode());
            assertTrue(geometry.nei().x() < previousRight, "larger scale reserves more width from the right");
            previousRight = geometry.nei().x();
        }
        assertEquals(0.0, NeiLayout.scaledWidth(120, Double.NaN));
        assertEquals(0.0, NeiLayout.scaledWidth(-1, 1.0));
        assertEquals(60.0, NeiLayout.scaledWidth(120, 0.1), "scale is clamped to the safe minimum");
        assertEquals(480.0, NeiLayout.scaledWidth(120, 100.0), "scale is clamped to the safe maximum");
    }

    @Test
    void oversizedClaimCollapsesR2ButNeverCoversNeiOrInventsHits() {
        Rect viewport = new Rect(0, 0, 480, 270);
        NeiLayout.Geometry geometry = NeiLayout.compute(viewport, NeiLayout.Panel.right(900));
        assertTrue(geometry.collapsed());
        assertTrue(geometry.paged());
        assertEquals(0.0, geometry.r2().w());
        assertEquals(viewport, geometry.nei());
        assertFalse(NeiLayout.overlaps(geometry.r2(), geometry.nei()));
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 10, 10));
        assertEquals(NeiLayout.Region.NEI, NeiLayout.hit(geometry, 479, 269));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(geometry, 480, 10));
        NeiLayout.Geometry hidden = NeiLayout.compute(viewport, new NeiLayout.Panel(NeiLayout.Side.RIGHT, Double.NaN, true));
        assertFalse(hidden.reserved(), "an invalid claim must degrade to the R2-only layout");
        assertEquals(viewport, hidden.r2());
        NeiLayout.Geometry negative = NeiLayout.compute(viewport, NeiLayout.Panel.left(-5));
        assertFalse(negative.reserved());
        assertEquals(viewport, negative.r2());
    }

    @Test
    void invalidViewportFallsBackToSafeMinimumAndDisablesHitTest() {
        NeiLayout.Geometry geometry = NeiLayout.compute(new Rect(0, 0, -3, 0), NeiLayout.Panel.right(100));
        assertTrue(geometry.invalid());
        assertNotNull(geometry.r2Layout());
        assertEquals(NeiLayout.SAFE_FALLBACK, geometry.viewport());
        assertEquals(NeiLayout.SAFE_FALLBACK, geometry.r2());
        assertFalse(geometry.reserved());
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(geometry, 10, 10));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(geometry, Double.NaN, 10));
        NeiLayout.Geometry nullViewport = NeiLayout.compute(null, NeiLayout.Panel.right(100));
        assertTrue(nullViewport.invalid());
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(nullViewport, 0, 0));
        assertEquals(NeiLayout.Region.NONE, NeiLayout.hit(null, 0, 0));
        assertFalse(NeiLayout.overlaps(null, new Rect(0, 0, 1, 1)));
    }
}
