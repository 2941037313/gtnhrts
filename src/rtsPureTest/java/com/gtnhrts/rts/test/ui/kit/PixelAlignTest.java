package com.gtnhrts.rts.test.ui.kit;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.ui.Rect;
import com.gtnhrts.rts.ui.kit.pixel.PixelAlign;
import org.junit.jupiter.api.Test;

class PixelAlignTest {
    @Test void snapRectHairlineAndBoundariesAtEveryScaleAndDpr() {
        double[] scales = {1, 2, 3}; double[] dprs = {1, 1.5, 2};
        for (double scale : scales) for (double dpr : dprs) {
            double ppu = scale * dpr;
            assertEquals(1.0, PixelAlign.hairline(ppu) * ppu, 1e-9);
            assertEquals(0.0, PixelAlign.snap(0.0, ppu), 0.0);
            for (double v : new double[]{0.1, 0.49, 0.51, 1.25, 123.37, 479.99}) {
                double snapped = PixelAlign.snap(v, ppu);
                assertEquals(Math.rint(snapped * ppu), snapped * ppu, 1e-8);
                assertTrue(Math.abs(snapped - v) <= 0.5 / ppu + 1e-9);
            }
            Rect src = new Rect(0.13, 0.27, 333.33, 177.77);
            Rect r = PixelAlign.snapRect(src, ppu);
            for (double value : new double[]{r.x()*ppu, r.y()*ppu, (r.x()+r.w())*ppu, (r.y()+r.h())*ppu}) {
                assertTrue(Math.abs(value - Math.rint(value)) < 1e-7, "physical edge at ppu " + ppu);
            }
            assertEquals(PixelAlign.snap(src.x() + src.w(), ppu), r.x() + r.w(), 1e-9);
            assertEquals(PixelAlign.snap(src.y() + src.h(), ppu), r.y() + r.h(), 1e-9);
        }
    }

    @Test void invalidInputsAreFailClosedAndHairlineFallsBackToOne() {
        assertEquals(0.0, PixelAlign.snap(Double.NaN, 2.0));
        assertEquals(3.0, PixelAlign.snap(3.0, 0.0)); assertEquals(1.0, PixelAlign.hairline(Double.NaN));
        assertEquals(new Rect(0,0,0,0), PixelAlign.snapRect(null, 2.0));
        Rect zero = PixelAlign.snapRect(new Rect(0,0,0,0), 2.0); assertEquals(0.0, zero.w());
        assertEquals(0.5, PixelAlign.snap(0.4, 2.0), 1e-9);
        assertEquals(0.5, PixelAlign.hairline(2.0));
    }
}
