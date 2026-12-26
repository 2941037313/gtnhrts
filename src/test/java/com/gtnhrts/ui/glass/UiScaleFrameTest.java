package com.gtnhrts.ui.glass;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UiScaleFrameTest {
    @Test void neutralScalePreservesTheAutomaticViewport() {
        assertEquals(.65, UiScaleFrame.pixelRatio(640, 360, 2));
        assertEquals(.75, UiScaleFrame.pixelRatio(960, 540, 2));
        assertEquals(1, UiScaleFrame.pixelRatio(1280, 720, 2));
        assertEquals(1.5, UiScaleFrame.pixelRatio(1920, 1080, 2));
        assertEquals(2.5, UiScaleFrame.pixelRatio(3840, 2160, Double.NaN));
    }

    @Test void textAndControlsRemainReachableAtTheScaleLimits() {
        for (int w : new int[]{320,480,640,960,1080,1920,2560,3840}) {
            int h = Math.max(240, w * 9 / 16);
            double base = UiScaleFrame.pixelRatio(w,h,2);
            double previous = 0;
            for (double preference = 1; preference <= 4; preference += .5) {
                double ratio = UiScaleFrame.pixelRatio(w,h,preference);
                assertTrue(ratio >= previous && ratio >= .65);
                assertTrue(w / ratio >= Math.min(900,w / base) - 1e-6);
                assertTrue(h / ratio >= Math.min(520,h / base) - 1e-6);
                previous = ratio;
            }
        }
    }
}
